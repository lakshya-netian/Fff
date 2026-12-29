package com.example.data

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "TapFlowAiEngine"
private const val PRIMARY_MODEL = "gemini-3.5-flash-lite"
private const val FALLBACK_MODEL = "gemini-4-hydrogen"
private const val PRIMARY_TIMEOUT_MS = 12_000L
private const val FALLBACK_TIMEOUT_MS = 20_000L
private const val MAX_HISTORY_TURNS = 16

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

class TapFlowAiEngine {

    private val insightsSchema = Schema.obj(
        properties = mapOf(
            "memories" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "content" to Schema.string(
                            description = "Concise, self-contained fact, preference, routine, project detail, or instruction the user stated."
                        ),
                        "category" to Schema.enumeration(
                            values = MemoryCategory.entries.map { it.name },
                            description = "Best matching memory category."
                        ),
                    )
                ),
                description = "New durable user facts, preferences, instructions, routines, or project notes to remember. Empty list if none."
            ),
            "lessons" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "mistake" to Schema.string(
                            description = "What mistake, wrong assumption, or unwanted behavior the user corrected."
                        ),
                        "correction" to Schema.string(
                            description = "Clear actionable rule to follow so this mistake is never repeated."
                        ),
                        "category" to Schema.enumeration(
                            values = LessonCategory.entries.map { it.name },
                            description = "Best matching lesson category."
                        ),
                        "severity" to Schema.enumeration(
                            values = LessonSeverity.entries.map { it.name },
                            description = "CRITICAL for explicit 'never do X' or repeated mistakes, IMPORTANT for clear corrections, STYLE for minor preferences."
                        ),
                    )
                ),
                description = "Corrections or mistakes the user pointed out so TapFlow stops repeating them. Empty list if none."
            ),
        )
    )

    private fun insightsConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = insightsSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val extractorSystemInstruction = content("system") {
        text(
            "You are TapFlow's Memory & Mistake-Learning Extractor.\n" +
                "Analyze the latest user message (and optional preceding assistant reply) to capture durable things to remember " +
                "and any mistakes/corrections the user wants avoided in the future.\n\n" +
                "Rules:\n" +
                "1. MEMORIES: Capture durable facts, personal details, names, locations, timezones, habits, preferences, ongoing projects, or standing instructions. Examples: 'Remember I prefer bullet points', 'My name is Alex', 'I live in Mumbai', 'Always explain simply'. Skip greetings or trivial one-off questions.\n" +
                "2. LESSONS (MISTAKES): Capture whenever the user corrects an error, says 'no', 'wrong', 'not like that', 'stop doing X', 'never do X', 'don't repeat that mistake', 'you forgot', or gives a rule about what NOT to do next time.\n" +
                "3. Do NOT duplicate items already listed in existing memories or existing lessons.\n" +
                "4. Keep every memory, mistake, and correction crisp, concrete, and self-contained."
        )
    }

    private val primaryExtractorModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = insightsConfig(ThinkingLevel.MINIMAL),
            systemInstruction = extractorSystemInstruction,
        )
    }

    private val fallbackExtractorModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = insightsConfig(ThinkingLevel.LOW),
            systemInstruction = extractorSystemInstruction,
        )
    }

    fun buildSystemPrompt(
        memories: List<MemoryItem>,
        lessons: List<MistakeLesson>,
    ): String {
        val activeLessons = lessons
            .filter { it.active }
            .sortedWith(
                compareBy<MistakeLesson> { it.parsedSeverity.sortOrder }
                    .thenByDescending { it.appliedCount }
            )
            .take(30)

        val activeMemories = memories
            .filter { it.active }
            .sortedByDescending { it.recallCount }
            .take(40)

        return buildString {
            appendLine("You are TapFlow, a personal AI assistant that remembers what the user tells you and learns from every mistake so it never repeats them.")
            appendLine("Before replying, silently check BOTH sections below:")
            appendLine("1. Verify your answer does NOT violate ANY Learned Mistake Guardrail.")
            appendLine("2. Apply relevant facts and preferences from the User Memory Vault naturally.")
            appendLine("3. If the user's CURRENT message shares a new preference/fact OR corrects a mistake, obey it IMMEDIATELY in this very reply and briefly confirm you noted it.")
            appendLine()

            if (activeLessons.isNotEmpty()) {
                appendLine("=== LEARNED MISTAKES & GUARDRAILS (STRICT — NEVER REPEAT) ===")
                activeLessons.forEachIndexed { index, lesson ->
                    appendLine(
                        "${index + 1}. [${lesson.severity} · ${lesson.category}] " +
                            "Past mistake: ${lesson.mistake} | Rule to follow instead: ${lesson.correction}"
                    )
                }
                appendLine()
            } else {
                appendLine("=== LEARNED MISTAKES & GUARDRAILS ===")
                appendLine("None logged yet. If the user corrects you, acknowledge it clearly and adjust right away.")
                appendLine()
            }

            if (activeMemories.isNotEmpty()) {
                appendLine("=== USER MEMORY VAULT ===")
                activeMemories.forEachIndexed { index, memory ->
                    appendLine("${index + 1}. [${memory.category}] ${memory.content}")
                }
                appendLine()
            } else {
                appendLine("=== USER MEMORY VAULT ===")
                appendLine("No saved memories yet.")
                appendLine()
            }

            appendLine("Keep responses helpful, honest, clear, and aligned with every rule above.")
        }.trim()
    }

    /**
     * Normalizes conversation history to satisfy Gemini's strict turn alternation contract:
     * - Consecutive same-role messages (e.g. after a failed request or retry) are merged.
     * - Leading model turns are dropped so history always begins with "user".
     * - Trailing user turns are dropped because [sendMessageStream] appends the next user turn.
     */
    private fun normalizeChatHistory(messages: List<ChatMessage>): List<Content> {
        val merged = mutableListOf<Pair<String, StringBuilder>>()

        for (msg in messages) {
            val text = msg.content.trim()
            if (text.isEmpty()) continue
            val role = if (msg.parsedRole == ChatRole.USER) "user" else "model"
            val last = merged.lastOrNull()
            if (last != null && last.first == role) {
                last.second.append("\n\n").append(text)
            } else {
                merged.add(role to StringBuilder(text))
            }
        }

        // Trim to the most recent turns while preserving valid user-first / model-last bounds
        val recent = if (merged.size > MAX_HISTORY_TURNS) {
            merged.subList(merged.size - MAX_HISTORY_TURNS, merged.size).toMutableList()
        } else {
            merged
        }

        while (recent.isNotEmpty() && recent.first().first != "user") {
            recent.removeAt(0)
        }
        while (recent.isNotEmpty() && recent.last().first != "model") {
            recent.removeAt(recent.lastIndex)
        }

        return recent.map { (role, buffer) ->
            content(role) { text(buffer.toString()) }
        }
    }

    private fun createChatModel(
        modelName: String,
        level: ThinkingLevel,
        systemPrompt: String,
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
        systemInstruction = content("system") { text(systemPrompt) },
    )

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in message }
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
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; failing over", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient error; failing over", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun streamReply(
        historyMessages: List<ChatMessage>,
        userMessage: String,
        memories: List<MemoryItem>,
        lessons: List<MistakeLesson>,
        onPartialText: (String) -> Unit,
    ): String {
        val systemPrompt = buildSystemPrompt(memories, lessons)
        val primary = createChatModel(PRIMARY_MODEL, ThinkingLevel.MINIMAL, systemPrompt)
        val fallback = createChatModel(FALLBACK_MODEL, ThinkingLevel.LOW, systemPrompt)
        val historyContents = normalizeChatHistory(historyMessages)

        return runWithFallback(primary = primary, fallback = fallback) { model ->
            val chat = model.startChat(history = historyContents)
            val accumulated = StringBuilder()
            chat.sendMessageStream(userMessage).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onPartialText(accumulated.toString())
                }
            }
            accumulated.toString().trim()
        }
    }

    suspend fun extractInsights(
        userMessage: String,
        previousAssistantMessage: String?,
        existingMemories: List<MemoryItem>,
        existingLessons: List<MistakeLesson>,
        captureMemories: Boolean,
        learnMistakes: Boolean,
    ): ExtractedInsights {
        if (!captureMemories && !learnMistakes) return ExtractedInsights()

        val prompt = buildString {
            appendLine("captureMemories=$captureMemories, learnMistakes=$learnMistakes")
            if (existingMemories.isNotEmpty()) {
                appendLine("Existing memories (do NOT duplicate):")
                existingMemories.take(30).forEach { appendLine("- ${it.content}") }
            }
            if (existingLessons.isNotEmpty()) {
                appendLine("Existing mistake lessons (do NOT duplicate):")
                existingLessons.take(30).forEach {
                    appendLine("- Mistake: ${it.mistake} | Rule: ${it.correction}")
                }
            }
            if (!previousAssistantMessage.isNullOrBlank()) {
                appendLine("Previous assistant reply:")
                appendLine(previousAssistantMessage.take(1500))
            }
            appendLine("Latest user message:")
            appendLine(userMessage.take(1800))
            appendLine("Extract ONLY new non-duplicate memories and mistake lessons.")
        }

        val rawJson = runWithFallback(
            primary = primaryExtractorModel,
            fallback = fallbackExtractorModel,
        ) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString().trim()
        }

        if (rawJson.isBlank()) return ExtractedInsights()

        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            Log.e(TAG, "Invalid JSON from insights extractor: $rawJson", e)
            return ExtractedInsights()
        }

        val newMemories = mutableListOf<MemoryDraft>()
        if (captureMemories) {
            val arr = root.optJSONArray("memories")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val content = obj.optString("content").trim()
                    if (content.length >= 4) {
                        newMemories.add(
                            MemoryDraft(
                                content = content.take(600),
                                category = MemoryCategory.fromRaw(obj.optString("category")),
                            )
                        )
                    }
                }
            }
        }

        val newLessons = mutableListOf<LessonDraft>()
        if (learnMistakes) {
            val arr = root.optJSONArray("lessons")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val mistake = obj.optString("mistake").trim()
                    val correction = obj.optString("correction").trim()
                    if (mistake.length >= 4 && correction.length >= 4) {
                        newLessons.add(
                            LessonDraft(
                                mistake = mistake.take(500),
                                correction = correction.take(600),
                                category = LessonCategory.fromRaw(obj.optString("category")),
                                severity = LessonSeverity.fromRaw(obj.optString("severity")),
                            )
                        )
                    }
                }
            }
        }

        return ExtractedInsights(
            memories = newMemories.take(3),
            lessons = newLessons.take(3),
        )
    }
}
