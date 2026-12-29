package com.example.automation

import android.content.Context
import android.util.Log
import com.example.core.TapFlowPrefs
import com.example.data.MemoryItem
import com.example.data.MistakeLesson
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "TapFlowAgentRunner"

// Flash-Lite (MINIMAL thinking) + multi-action batching cuts per-step gaps to ~0.1–0.4s.
private const val PRIMARY_MODEL = "gemini-3.5-flash-lite"
private const val FALLBACK_MODEL = "gemini-4-hydrogen"
private const val PRIMARY_TIMEOUT_MS = 7_000L
private const val FALLBACK_TIMEOUT_MS = 12_000L
private const val MAX_PLANNER_ROUNDS = 12
private const val MAX_TOTAL_STEPS = 24
private const val MAX_TOTAL_FAILURES = 6
private const val MAX_CONSECUTIVE_SAME_FAILURES = 3

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable", "overloaded", "high demand", "resource exhausted",
    "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded",
)

data class AgentRunOutcome(
    val finalSpokenReply: String,
    val steps: List<AgentStepLog>,
    val learnedFailureMistake: Pair<String, String>? = null,
    val wasFastLocalCommand: Boolean = false,
)

private data class PlannedBatch(
    val actions: List<AgentDecision>,
    val spokenReply: String,
    val done: Boolean,
)

class TapFlowAgentRunner {

    private val actionItemSchema = Schema.obj(
        properties = mapOf(
            "a" to Schema.enumeration(
                values = AgentActionType.entries.map { it.name },
                description = "Action type."
            ),
            "t" to Schema.string(description = "App name, exact visible text label, or text to type; LEAVE EMPTY for pure visual TAP_XY/DOUBLE_TAP/LONG_PRESS/DRAG."),
            "x" to Schema.double(description = "EXACT normalized start/tap X (0.0=left, 1.0=right) read directly from screenshot or control list."),
            "y" to Schema.double(description = "EXACT normalized start/tap Y (0.0=top, 1.0=bottom) read directly from screenshot or control list."),
            "x2" to Schema.double(description = "End X (0.0..1.0) for DRAG or custom SWIPE."),
            "y2" to Schema.double(description = "End Y (0.0..1.0) for DRAG or custom SWIPE."),
            "ms" to Schema.integer(description = "Duration ms for DRAG (default 420) or LONG_PRESS (default 700)."),
            "d" to Schema.enumeration(
                values = listOf("UP", "DOWN", "LEFT", "RIGHT"),
                description = "For SCROLL/SWIPE, or PINCH (UP=zoom in, DOWN=zoom out)."
            ),
        )
    )

    // Multi-action batch schema lets Gemini return 1-6 chained steps in ONE round-trip
    // so predictable sequences execute back-to-back in ~0.2s per step!
    private val batchSchema = Schema.obj(
        properties = mapOf(
            "actions" to Schema.array(
                items = actionItemSchema,
                description = "1 to 6 sequential actions to run back-to-back right now. Chain predictable steps (e.g. TAP_TEXT search -> TYPE_TEXT query -> PRESS_ENTER, or multiple SCROLLs)."
            ),
            "say" to Schema.string(description = "Ultra-short spoken update (2-8 words)."),
            "done" to Schema.boolean(description = "True if the whole goal completes after these actions."),
        )
    )

    private fun plannerConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = batchSchema
        maxOutputTokens = 4096
        temperature = 0.1f
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private var cachedContextKey: Int = 0
    private var cachedPrimary: GenerativeModel? = null
    private var cachedFallback: GenerativeModel? = null

    private fun getModels(systemText: String): Pair<GenerativeModel, GenerativeModel> {
        val key = systemText.hashCode()
        val p = cachedPrimary
        val f = cachedFallback
        if (key == cachedContextKey && p != null && f != null) return p to f

        val systemInstruction = content("system") { text(systemText) }
        val primary = Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = plannerConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemInstruction,
        )
        val fallback = Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = plannerConfig(ThinkingLevel.LOW),
            systemInstruction = systemInstruction,
        )
        cachedContextKey = key
        cachedPrimary = primary
        cachedFallback = fallback
        return primary to fallback
    }

    private fun buildPlannerSystemPrompt(
        memories: List<MemoryItem>,
        lessons: List<MistakeLesson>,
        accessibilityConnected: Boolean,
    ): String {
        val activeLessons = lessons
            .filter { it.active }
            .sortedWith(compareBy<MistakeLesson> { it.parsedSeverity.sortOrder }.thenByDescending { it.appliedCount })
            .take(12)

        val activeMemories = memories
            .filter { it.active }
            .sortedByDescending { it.recallCount }
            .take(12)

        return buildString {
            appendLine("TapFlow ultra-fast visual Android control agent. Accessibility:$accessibilityConnected.")
            appendLine("You continuously see the user's LIVE SCREEN FRAME in memory (never saved to phone storage), plus Accessibility text controls if available.")
            appendLine("Ignore the tiny teal 'TF' floating bubble if visible.")
            appendLine("Coordinates are normalized: (0.0, 0.0)=TOP-LEFT, (1.0, 1.0)=BOTTOM-RIGHT.")
            appendLine("VISUAL GROUNDING RULES:")
            appendLine("- For ANY visual button, game UI (e.g. 'Luck Royale', 'Spin', 'OK', 'Start'), close 'X', icon, or canvas item: LOOK at the screenshot pixels and emit TAP_XY with the EXACT center (x,y) of that visible element!")
            appendLine("- For labeled standard Android controls, TAP_TEXT or exact TAP_XY from the screenshot both work.")
            appendLine("- NEVER guess (0.5, 0.5) unless the target is actually in the exact center of the screenshot!")
            appendLine("- For dragging/sliding/moving/custom swipes, emit DRAG with start (x,y), end (x2,y2), and ms duration.")
            appendLine("- For press-and-hold, emit LONG_PRESS with (x,y) and ms duration (e.g. 700).")
            appendLine("- For double tap, emit DOUBLE_TAP with (x,y).")
            appendLine("- For zoom in/out, emit PINCH with center (x,y) and d='UP' (in) or 'DOWN' (out).")
            appendLine("- Multi-step flows (e.g. 'open luck royale and spin'): tap 'Luck Royale', stop the batch (done=false), inspect the NEW screenshot, then find and tap the exact 'Spin' button!")
            appendLine("- SELF-HEALING RECOVERY: Whenever ANY problem, popup, ad, permission dialog, error banner, wrong screen, loading spinner, or failed tap happens, DO NOT give up! Read the live screen carefully, fix/dismiss the obstacle (tap 'X', 'Close', 'Skip', 'Allow', 'OK', 'Retry', 'Not now', GLOBAL_BACK, SCROLL, or WAIT), then CONTINUE and COMPLETE the original user goal until done!")
            appendLine("- Never mark done=true until the final goal is truly reached on screen.")
            appendLine("Batch 1-6 obvious visible steps together when safe (e.g. TAP_TEXT search -> TYPE_TEXT -> PRESS_ENTER).")
            appendLine("Actions: OPEN_APP(t), TAP_TEXT(t), TAP_XY(x,y), DOUBLE_TAP(x,y), LONG_PRESS(x,y,ms), DRAG(x,y,x2,y2,ms), PINCH(x,y,d), TYPE_TEXT(t), PRESS_ENTER, SCROLL(d), SWIPE(d or x,y,x2,y2), GLOBAL_BACK, GLOBAL_HOME, GLOBAL_RECENTS, OPEN_NOTIFICATIONS, OPEN_QUICK_SETTINGS, READ_SCREEN, WAIT, DONE, ASK_USER, CANNOT_DO.")
            appendLine("If Accessibility=false and action needs tapping/dragging/reading -> [CANNOT_DO], done=true.")
            appendLine("say: 2-8 words max (or 1 concise visual sentence describing the live screen on READ_SCREEN).")
            if (activeLessons.isNotEmpty()) {
                appendLine("GUARDRAILS:")
                activeLessons.forEachIndexed { i, l ->
                    appendLine("${i + 1}. Avoid:${l.mistake.take(70)} -> Do:${l.correction.take(90)}")
                }
            }
            if (activeMemories.isNotEmpty()) {
                appendLine("MEMORIES:")
                activeMemories.forEachIndexed { i, m ->
                    appendLine("${i + 1}. ${m.content.take(70)}")
                }
            }
        }.trim()
    }

    /**
     * Parses single or compound commands locally ("go home and open notifications",
     * "open settings and scroll down", "scroll down twice", "tap Wi-Fi", "type hello")
     * with ZERO cloud round-trip (0.1–0.4s total execution!).
     */
    private suspend fun tryInstantLocalCommand(
        context: Context,
        rawCommand: String,
        accessibilityOn: Boolean,
        onStepProgress: (AgentStepLog, List<AgentStepLog>) -> Unit,
        onSpokenPreview: (String) -> Unit,
    ): AgentRunOutcome? {
        val cleaned = rawCommand.trim().lowercase().replace(Regex("[.!?]+$"), "").trim()
        if (cleaned.isEmpty()) return null

        val clauses = cleaned
            .split(Regex("\\s*(?:,\\s*then\\s+|\\s+and\\s+then\\s+|\\s+then\\s+|\\s+and\\s+|,)\\s*"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (clauses.isEmpty() || clauses.size > 6) return null

        // Resolve EVERY clause to a local deterministic action — if ANY clause needs AI reasoning,
        // bail out cleanly so Gemini handles the whole goal intelligently.
        val planned = mutableListOf<AgentDecision>()
        for (clause in clauses) {
            val resolved = resolveClauseLocally(context, clause, accessibilityOn) ?: return null
            planned.addAll(resolved)
        }
        if (planned.isEmpty() || planned.size > 8) return null
        // Multi-step commands that mix app launches + taps often target visual game/canvas screens;
        // let the multimodal screenshot planner execute them accurately end-to-end.
        if (clauses.size > 1 && planned.any { it.actionType == AgentActionType.TAP_TEXT }) return null

        val steps = mutableListOf<AgentStepLog>()
        var lastReply = "Done."
        for ((idx, decision) in planned.withIndex()) {
            currentCoroutineContext().ensureActive()
            val eventSeqBefore = TapFlowAccessibilityBridge.currentEventSeq()
            val result = if (decision.actionType == AgentActionType.TAP_TEXT) {
                TapFlowAccessibilityBridge.tryTapTextNow(decision.targetText)
                    ?: TapFlowAccessibilityBridge.executeDecision(context, decision)
            } else {
                TapFlowAccessibilityBridge.executeDecision(context, decision)
            }

            val summary = formatTargetSummary(decision)
            val log = AgentStepLog(
                stepNumber = idx + 1,
                actionType = decision.actionType,
                targetSummary = summary,
                spokenReply = decision.spokenReply,
                succeeded = result.succeeded,
                detail = result.detail,
            )
            steps.add(log)
            lastReply = if (result.succeeded) decision.spokenReply.ifBlank { result.detail } else result.detail
            onStepProgress(log, steps.toList())
            if (!result.succeeded) {
                // If local tap failed inside a multi-step command, hand off gracefully by returning null
                // only when nothing else has executed yet; otherwise report cleanly.
                if (idx == 0 && decision.actionType == AgentActionType.TAP_TEXT) return null
                break
            }
            if (idx < planned.lastIndex) {
                smartWaitAfterAction(decision.actionType, eventSeqBefore)
            }
        }

        onSpokenPreview(lastReply)
        return AgentRunOutcome(
            finalSpokenReply = lastReply,
            steps = steps.toList(),
            wasFastLocalCommand = true,
        )
    }

    private fun resolveClauseLocally(
        context: Context,
        clause: String,
        accessibilityOn: Boolean,
    ): List<AgentDecision>? {
        fun single(type: AgentActionType, target: String = "", dir: String = "DOWN", say: String) =
            listOf(AgentDecision("", say, type, target, 0.5f, 0.5f, dir, true))

        // Repeat count support: e.g. "scroll down twice" / "scroll up 3 times"
        val repeatMatch = Regex("^(scroll|swipe)\\s+(up|down|left|right)(?:\\s+(twice|\\d+\\s*times?))?$").matchEntire(clause)
        if (repeatMatch != null) {
            if (!accessibilityOn) return null
            val dir = repeatMatch.groupValues[2].uppercase()
            val repToken = repeatMatch.groupValues[3]
            val count = when {
                repToken == "twice" -> 2
                repToken.isNotBlank() -> repToken.substringBefore(" ").toIntOrNull()?.coerceIn(1, 5) ?: 1
                else -> 1
            }
            val type = if (repeatMatch.groupValues[1] == "swipe") AgentActionType.SWIPE else AgentActionType.SCROLL
            return List(count) {
                AgentDecision("", "Scrolling ${dir.lowercase()}.", type, "", 0.5f, 0.5f, dir, true)
            }
        }

        return when (clause) {
            "go home", "home", "home screen" -> if (accessibilityOn) single(AgentActionType.GLOBAL_HOME, say = "Going home.") else null
            "go back", "back" -> if (accessibilityOn) single(AgentActionType.GLOBAL_BACK, say = "Going back.") else null
            "recents", "recent apps", "open recents" -> if (accessibilityOn) single(AgentActionType.GLOBAL_RECENTS, say = "Opening recents.") else null
            "open notifications", "notifications", "show notifications" -> if (accessibilityOn) single(AgentActionType.OPEN_NOTIFICATIONS, say = "Opening notifications.") else null
            "quick settings", "open quick settings" -> if (accessibilityOn) single(AgentActionType.OPEN_QUICK_SETTINGS, say = "Opening quick settings.") else null
            "press enter", "enter", "submit", "search" -> if (accessibilityOn) single(AgentActionType.PRESS_ENTER, say = "Submitting.") else null
            else -> {
                when {
                    clause.startsWith("open ") || clause.startsWith("launch ") -> {
                        val appQuery = clause.removePrefix("open ").removePrefix("launch ").trim()
                        if (appQuery.isEmpty()) return null
                        if (TapFlowAccessibilityBridge.canLaunchAppFast(context, appQuery)) {
                            single(AgentActionType.OPEN_APP, target = appQuery, say = "Opening $appQuery.")
                        } else null
                    }
                    accessibilityOn && (clause.startsWith("tap ") || clause.startsWith("click ") || clause.startsWith("press ")) -> {
                        val label = clause.removePrefix("tap ").removePrefix("click ").removePrefix("press ").trim()
                        // Support direct screen-zone taps anywhere on screen instantly
                        val zone = resolveScreenZone(label)
                        val looksVisualOrDescriptive = label.length <= 1 ||
                            label.startsWith("the ") ||
                            label.startsWith("on ") ||
                            label.contains("button") ||
                            label.contains("icon") ||
                            label.contains("close") ||
                            label.contains("cross") ||
                            label.contains("arrow") ||
                            label.contains("image") ||
                            label.contains("photo") ||
                            label.contains("spin")
                        if (zone != null) {
                            val (zx, zy, zName) = zone
                            listOf(AgentDecision("", "Tapping $zName.", AgentActionType.TAP_XY, "", zx, zy, "DOWN", true))
                        } else if (!looksVisualOrDescriptive && label.length <= 40) {
                            single(AgentActionType.TAP_TEXT, target = label, say = "Tapping $label.")
                        } else null
                    }
                    accessibilityOn && (clause.startsWith("type ") || clause.startsWith("write ")) -> {
                        val text = clause.removePrefix("type ").removePrefix("write ").trim()
                        if (text.isNotEmpty()) single(AgentActionType.TYPE_TEXT, target = text, say = "Typed.") else null
                    }
                    else -> null
                }
            }
        }
    }

    private fun resolveScreenZone(raw: String): Triple<Float, Float, String>? {
        val clean = raw.replace("-", " ").replace(Regex("\\s+"), " ").trim()
        return when (clean) {
            "top left", "upper left" -> Triple(0.12f, 0.10f, "top left")
            "top right", "upper right" -> Triple(0.88f, 0.10f, "top right")
            "top", "top center", "top middle", "upper center" -> Triple(0.50f, 0.10f, "top")
            "bottom left", "lower left" -> Triple(0.15f, 0.90f, "bottom left")
            "bottom right", "lower right" -> Triple(0.86f, 0.90f, "bottom right")
            "bottom", "bottom center", "bottom middle", "lower center" -> Triple(0.50f, 0.90f, "bottom")
            "left", "left side", "middle left" -> Triple(0.15f, 0.50f, "left side")
            "right", "right side", "middle right" -> Triple(0.85f, 0.50f, "right side")
            "center", "middle", "screen center" -> Triple(0.50f, 0.50f, "center")
            else -> null
        }
    }

    private suspend fun smartWaitAfterAction(type: AgentActionType, eventSeqBefore: Long) {
        when (type) {
            AgentActionType.OPEN_APP -> TapFlowAccessibilityBridge.waitForScreenChange(
                previousSeq = eventSeqBefore, minDelayMs = 130L, maxWaitMs = 420L, settleMs = 30L
            )
            AgentActionType.WAIT -> delay(260L)
            AgentActionType.DRAG -> TapFlowAccessibilityBridge.waitForScreenChange(
                previousSeq = eventSeqBefore, minDelayMs = 100L, maxWaitMs = 260L, settleMs = 25L
            )
            AgentActionType.LONG_PRESS, AgentActionType.DOUBLE_TAP, AgentActionType.PINCH -> TapFlowAccessibilityBridge.waitForScreenChange(
                previousSeq = eventSeqBefore, minDelayMs = 110L, maxWaitMs = 260L, settleMs = 25L
            )
            AgentActionType.TYPE_TEXT, AgentActionType.PRESS_ENTER -> TapFlowAccessibilityBridge.waitForScreenChange(
                previousSeq = eventSeqBefore, minDelayMs = 25L, maxWaitMs = 110L, settleMs = 15L
            )
            AgentActionType.SCROLL, AgentActionType.SWIPE -> TapFlowAccessibilityBridge.waitForScreenChange(
                previousSeq = eventSeqBefore, minDelayMs = 40L, maxWaitMs = 180L, settleMs = 20L
            )
            AgentActionType.TAP_TEXT, AgentActionType.TAP_XY -> TapFlowAccessibilityBridge.waitForScreenChange(
                previousSeq = eventSeqBefore, minDelayMs = 80L, maxWaitMs = 250L, settleMs = 25L
            )
            else -> TapFlowAccessibilityBridge.waitForScreenChange(
                previousSeq = eventSeqBefore, minDelayMs = 35L, maxWaitMs = 160L, settleMs = 20L
            )
        }
    }

    private fun formatTargetSummary(decision: AgentDecision): String = when (decision.actionType) {
        AgentActionType.TAP_XY, AgentActionType.DOUBLE_TAP, AgentActionType.LONG_PRESS ->
            "(${"%.2f".format(decision.x)}, ${"%.2f".format(decision.y)})"
        AgentActionType.DRAG ->
            "(${"%.2f".format(decision.x)},${"%.2f".format(decision.y)})→(${"%.2f".format(decision.endX)},${"%.2f".format(decision.endY)})"
        AgentActionType.PINCH -> if (decision.direction.equals("UP", true)) "Zoom in" else "Zoom out"
        AgentActionType.SCROLL, AgentActionType.SWIPE -> decision.direction
        AgentActionType.OPEN_APP, AgentActionType.TAP_TEXT, AgentActionType.TYPE_TEXT -> decision.targetText
        else -> decision.actionType.label
    }.ifBlank { decision.actionType.label }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Fast planner timed out after ${PRIMARY_TIMEOUT_MS}ms; failing over", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Fast planner transient error; failing over", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun runCommand(
        context: Context,
        userCommand: String,
        memories: List<MemoryItem>,
        lessons: List<MistakeLesson>,
        onStepProgress: (AgentStepLog, List<AgentStepLog>) -> Unit,
        onSpokenPreview: (String) -> Unit,
    ): AgentRunOutcome {
        var accessibilityOn = TapFlowAccessibilityBridge.isConnected.value
        if (!accessibilityOn && TapFlowAccessibilityBridge.isEnabledInSettings(context)) {
            accessibilityOn = TapFlowAccessibilityBridge.waitForConnection(timeoutMs = 350L)
        }

        // Zero-gap local fast path (supports chained commands too!)
        tryInstantLocalCommand(context, userCommand, accessibilityOn, onStepProgress, onSpokenPreview)?.let {
            return it
        }

        val systemText = buildPlannerSystemPrompt(memories, lessons, accessibilityOn)
        val (primary, fallback) = getModels(systemText)

        val steps = mutableListOf<AgentStepLog>()
        var lastReply = "Done."
        var failedAttempts = 0
        var lastFailureSignature = ""
        var consecutiveSameFailures = 0
        var activeRecoveryNote: String? = null
        var lastFailedDetail: Pair<String, String>? = null
        var stopAll = false

        for (round in 1..MAX_PLANNER_ROUNDS) {
            if (stopAll || steps.size >= MAX_TOTAL_STEPS) break
            currentCoroutineContext().ensureActive()

            val screenSummary = if (accessibilityOn) {
                TapFlowAccessibilityBridge.readScreenSnapshot()?.toCompactPromptSummary()
                    ?: "Screen unreadable."
            } else {
                "Accessibility OFF."
            }

            // Grab instant rolling live frame from RAM (or capture fresh if invalidated/stale)
            val screenshot = if (accessibilityOn) {
                TapFlowAccessibilityBridge.copyLatestOrCaptureFrame(maxLongEdgePx = 720, maxAgeMs = 1200L)
            } else {
                null
            }

            val prompt = buildString {
                appendLine("Goal: $userCommand (round $round/$MAX_PLANNER_ROUNDS)")
                if (screenshot != null) {
                    appendLine("Live frame attached (${screenshot.width}x${screenshot.height}). Inspect pixels directly for popups, buttons, icons, and text.")
                }
                if (!activeRecoveryNote.isNullOrBlank()) {
                    appendLine("RECOVERY REQUIRED: $activeRecoveryNote")
                    appendLine("Diagnose the blocker on the live screen, fix/dismiss it using a DIFFERENT approach, then continue and finish the original Goal!")
                }
                appendLine(screenSummary)
                if (steps.isNotEmpty()) {
                    appendLine("Done:")
                    steps.takeLast(8).forEach { s ->
                        appendLine("- ${s.actionType.name}(${s.targetSummary})=${if (s.succeeded) "OK" else "FAIL"}:${s.detail.take(55)}")
                    }
                }
            }

            val rawJson = try {
                val multimodalContent = content("user") {
                    if (screenshot != null) {
                        image(screenshot)
                    }
                    text(prompt)
                }
                runWithFallback(primary, fallback) { model ->
                    val buffer = StringBuilder()
                    model.generateContentStream(multimodalContent).collect { chunk ->
                        buffer.append(chunk.text.orEmpty())
                    }
                    buffer.toString().trim()
                }
            } finally {
                if (screenshot != null && !screenshot.isRecycled) {
                    screenshot.recycle()
                }
            }

            if (rawJson.isBlank()) {
                lastReply = "Couldn't plan next step."
                break
            }

            val batch = parseBatch(rawJson) ?: run {
                lastReply = "Planning format error. Try again."
                break
            }

            if (batch.spokenReply.isNotBlank()) {
                lastReply = batch.spokenReply
                onSpokenPreview(batch.spokenReply)
            }

            for ((idx, decision) in batch.actions.withIndex()) {
                if (steps.size >= MAX_TOTAL_STEPS) break
                currentCoroutineContext().ensureActive()

                val targetSummary = formatTargetSummary(decision)
                val eventSeqBefore = TapFlowAccessibilityBridge.currentEventSeq()
                val result = TapFlowAccessibilityBridge.executeDecision(context, decision)
                if (decision.actionType != AgentActionType.READ_SCREEN &&
                    decision.actionType != AgentActionType.DONE &&
                    decision.actionType != AgentActionType.ASK_USER &&
                    decision.actionType != AgentActionType.CANNOT_DO
                ) {
                    TapFlowAccessibilityBridge.invalidateLatestFrame()
                }

                val log = AgentStepLog(
                    stepNumber = steps.size + 1,
                    actionType = decision.actionType,
                    targetSummary = targetSummary,
                    spokenReply = batch.spokenReply,
                    succeeded = result.succeeded,
                    detail = result.detail,
                )
                steps.add(log)
                onStepProgress(log, steps.toList())

                var roundFailed = false
                if (!result.succeeded) {
                    roundFailed = true
                    failedAttempts++
                    val sig = "${decision.actionType.name}|$targetSummary"
                    if (sig == lastFailureSignature) {
                        consecutiveSameFailures++
                    } else {
                        lastFailureSignature = sig
                        consecutiveSameFailures = 1
                    }
                    activeRecoveryNote =
                        "Step ${decision.actionType.name}(\"$targetSummary\") failed: ${result.detail}. " +
                            "Try visual TAP_XY, dismissing any popup/ad/dialog, scrolling, or GLOBAL_BACK."
                    lastFailedDetail = "Action ${decision.actionType.name} on \"$targetSummary\" failed: ${result.detail}" to
                        "When handling \"${userCommand.take(100)}\", recover if ${decision.actionType.name} on \"$targetSummary\" fails by inspecting live screen for blockers and using visual coordinates."
                    val allowAutoRecover = TapFlowPrefs.isAutoRecoverEnabled(context)
                    if (!allowAutoRecover ||
                        decision.actionType == AgentActionType.CANNOT_DO ||
                        failedAttempts >= MAX_TOTAL_FAILURES ||
                        consecutiveSameFailures >= MAX_CONSECUTIVE_SAME_FAILURES
                    ) {
                        lastReply = batch.spokenReply.ifBlank { result.detail }
                        stopAll = true
                    } else {
                        onSpokenPreview("Fixing obstacle and continuing…")
                        // Wait briefly so any transition/dialog settles before re-reading the screen
                        smartWaitAfterAction(AgentActionType.WAIT, eventSeqBefore)
                    }
                    // Stop the rest of THIS batch so Gemini inspects the fresh screen and recovers immediately!
                    break
                } else {
                    consecutiveSameFailures = 0
                    lastFailureSignature = ""
                    activeRecoveryNote = null
                }

                if (decision.actionType == AgentActionType.READ_SCREEN) {
                    val reply = if (batch.spokenReply.isNotBlank() && result.detail.startsWith("No readable controls")) {
                        batch.spokenReply
                    } else {
                        result.detail.ifBlank { batch.spokenReply }
                    }
                    lastReply = reply
                    onSpokenPreview(reply)
                    stopAll = true
                    break
                }

                if (decision.actionType == AgentActionType.DONE ||
                    decision.actionType == AgentActionType.ASK_USER ||
                    decision.actionType == AgentActionType.CANNOT_DO
                ) {
                    stopAll = true
                    break
                }

                // Only wait if another action follows or another planner round will re-read the screen
                val hasMoreActionsInBatch = idx < batch.actions.lastIndex
                if (hasMoreActionsInBatch || !batch.done) {
                    smartWaitAfterAction(decision.actionType, eventSeqBefore)
                }
            }

            if (batch.done && activeRecoveryNote == null) {
                break
            }
        }

        return AgentRunOutcome(
            finalSpokenReply = lastReply,
            steps = steps.toList(),
            learnedFailureMistake = if (failedAttempts >= 2) lastFailedDetail else null,
        )
    }

    private fun ScreenSnapshot.toCompactPromptSummary(): String = buildString {
        append("App:").append(packageName.substringAfterLast('.'))
        if (elements.isEmpty()) {
            append(" | No controls")
            return@buildString
        }
        appendLine()
        elements.take(65).forEach { el ->
            val f = buildString {
                if (el.clickable) append('c')
                if (el.editable) append('e')
                if (el.scrollable) append('s')
            }
            append(el.index).append(" \"").append(el.label).append("\" ")
            if (f.isNotEmpty()) append("[$f] ")
            append("(%.2f,%.2f)".format(el.centerXNorm, el.centerYNorm))
            appendLine()
        }
    }.trim()

    private fun parseBatch(rawJson: String): PlannedBatch? {
        return try {
            val obj = JSONObject(rawJson)
            val say = obj.optString("say").trim()
            val done = obj.optBoolean("done", false)
            val arr = obj.optJSONArray("actions")
            val actions = mutableListOf<AgentDecision>()
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), 6)) {
                    val item = arr.optJSONObject(i) ?: continue
                    actions.add(
                        AgentDecision(
                            thought = "",
                            spokenReply = say,
                            actionType = AgentActionType.fromRaw(item.optString("a")),
                            targetText = item.optString("t").trim(),
                            x = item.optDouble("x", 0.5).toFloat().coerceIn(0.01f, 0.99f),
                            y = item.optDouble("y", 0.5).toFloat().coerceIn(0.01f, 0.99f),
                            direction = item.optString("d", "DOWN").uppercase(),
                            done = done && i == arr.length() - 1,
                            endX = item.optDouble("x2", 0.5).toFloat().coerceIn(0.01f, 0.99f),
                            endY = item.optDouble("y2", 0.5).toFloat().coerceIn(0.01f, 0.99f),
                            durationMs = item.optLong("ms", 0L).coerceIn(0L, 2500L),
                        )
                    )
                }
            }
            if (actions.isEmpty()) return null
            PlannedBatch(actions = actions, spokenReply = say, done = done)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse agent batch JSON: $rawJson", e)
            null
        }
    }
}
