package com.example.automation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AgentActionType(val label: String) {
    OPEN_APP("Open app"),
    TAP_TEXT("Tap control"),
    TAP_XY("Tap screen"),
    DOUBLE_TAP("Double tap"),
    LONG_PRESS("Long press"),
    DRAG("Drag"),
    PINCH("Pinch"),
    TYPE_TEXT("Type text"),
    SCROLL("Scroll"),
    SWIPE("Swipe"),
    GLOBAL_BACK("Go back"),
    GLOBAL_HOME("Go home"),
    GLOBAL_RECENTS("Recents"),
    OPEN_NOTIFICATIONS("Notifications"),
    OPEN_QUICK_SETTINGS("Quick settings"),
    PRESS_ENTER("Submit"),
    WAIT("Wait"),
    READ_SCREEN("Read screen"),
    DONE("Done"),
    ASK_USER("Needs input"),
    CANNOT_DO("Cannot do");

    companion object {
        fun fromRaw(raw: String?): AgentActionType =
            entries.firstOrNull { it.name == raw?.uppercase() } ?: DONE
    }
}

enum class AgentPhase(val label: String) {
    IDLE("Ready"),
    LISTENING("Listening…"),
    THINKING("Planning…"),
    ACTING("Controlling screen…"),
    SPEAKING("Speaking…"),
    ERROR("Needs attention"),
}

data class ScreenElementInfo(
    val index: Int,
    val label: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val centerXNorm: Float,
    val centerYNorm: Float,
)

data class ScreenSnapshot(
    val packageName: String,
    val widthPx: Int,
    val heightPx: Int,
    val elements: List<ScreenElementInfo>,
) {
    fun toPromptSummary(): String = buildString {
        appendLine("Current foreground app package: $packageName")
        appendLine("Visible UI elements (${elements.size}):")
        if (elements.isEmpty()) {
            appendLine("(No readable UI controls found on this screen)")
        } else {
            elements.take(65).forEach { el ->
                val flags = buildList {
                    if (el.clickable) add("clickable")
                    if (el.editable) add("editable")
                    if (el.scrollable) add("scrollable")
                }.joinToString(",")
                val pos = "(x=${"%.2f".format(el.centerXNorm)}, y=${"%.2f".format(el.centerYNorm)})"
                appendLine("[${el.index}] \"${el.label}\" ${el.className} [$flags] $pos")
            }
        }
    }.trim()
}

data class ActionResult(
    val succeeded: Boolean,
    val detail: String,
)

data class AgentDecision(
    val thought: String,
    val spokenReply: String,
    val actionType: AgentActionType,
    val targetText: String,
    val x: Float,
    val y: Float,
    val direction: String,
    val done: Boolean,
    val endX: Float = 0.5f,
    val endY: Float = 0.5f,
    val durationMs: Long = 0L,
)

data class AgentStepLog(
    val stepNumber: Int,
    val actionType: AgentActionType,
    val targetSummary: String,
    val spokenReply: String,
    val succeeded: Boolean,
    val detail: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class AgentRuntimeState(
    val phase: AgentPhase = AgentPhase.IDLE,
    val activeCommand: String = "",
    val liveTranscript: String = "",
    val lastSpokenReply: String = "",
    val currentPackage: String = "",
    val steps: List<AgentStepLog> = emptyList(),
    val lastError: String? = null,
    val voiceRms: Float = 0f,
    val isOverlayActive: Boolean = false,
    val isLiveVisionActive: Boolean = false,
    val liveVisionAvailable: Boolean = false,
    val isWakeWordListening: Boolean = false,
    val isWakeWordTesting: Boolean = false,
)

data class TapIndicatorEvent(
    val xPx: Float,
    val yPx: Float,
    val nonce: Long,
)

/**
 * Shared live runtime state connecting MainActivity, AgentScreen,
 * TapFlowAccessibilityService, and FloatingControllerService.
 */
object TapFlowAgentStateHolder {
    private val _state = MutableStateFlow(AgentRuntimeState())
    val state: StateFlow<AgentRuntimeState> = _state.asStateFlow()

    private val _tapIndicator = MutableStateFlow<TapIndicatorEvent?>(null)
    val tapIndicator: StateFlow<TapIndicatorEvent?> = _tapIndicator.asStateFlow()

    var pendingCommandHandler: ((String) -> Unit)? = null
    var pendingStopHandler: (() -> Unit)? = null
    var pendingMicTriggerHandler: (() -> Unit)? = null

    fun update(transform: (AgentRuntimeState) -> AgentRuntimeState) {
        _state.value = transform(_state.value)
    }

    fun emitTapIndicator(xPx: Float, yPx: Float) {
        _tapIndicator.value = TapIndicatorEvent(xPx, yPx, System.nanoTime())
    }

    fun submitCommandFromOverlay(command: String) {
        val clean = command.trim()
        if (clean.isNotEmpty()) {
            pendingCommandHandler?.invoke(clean)
        }
    }

    fun stopFromOverlay() {
        pendingStopHandler?.invoke()
    }

    fun triggerVoiceFromOverlay() {
        pendingMicTriggerHandler?.invoke()
    }
}
