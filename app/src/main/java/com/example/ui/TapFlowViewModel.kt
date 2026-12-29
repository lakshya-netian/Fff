package com.example.ui

import android.content.Context
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.automation.AgentPhase
import com.example.automation.AgentRuntimeState
import com.example.automation.AgentStepLog
import com.example.automation.FloatingControllerService
import com.example.automation.TapFlowAccessibilityBridge
import com.example.automation.TapFlowAgentRunner
import com.example.automation.TapFlowAgentStateHolder
import com.example.automation.VoiceEngine
import com.example.core.TapFlowPrefs
import com.example.data.ChatMessage
import com.example.data.ChatRole
import com.example.data.DataUiState
import com.example.data.LessonCategory
import com.example.data.LessonSeverity
import com.example.data.LessonSource
import com.example.data.MemoryCategory
import com.example.data.MemoryItem
import com.example.data.MemorySource
import com.example.data.MistakeLesson
import com.example.data.TapFlowAiEngine
import com.example.data.TapFlowRepository
import com.example.data.UserProfile
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "TapFlowViewModel"

sealed interface ChatStreamState {
    data object Idle : ChatStreamState
    data object Thinking : ChatStreamState
    data class Streaming(val partialText: String) : ChatStreamState
    data class Error(val message: String, val unsavedReply: String? = null) : ChatStreamState
}

class TapFlowViewModel(
    private val userId: String,
    private val appContext: Context,
    private val repository: TapFlowRepository,
    private val aiEngine: TapFlowAiEngine = TapFlowAiEngine(),
    private val agentRunner: TapFlowAgentRunner = TapFlowAgentRunner(),
) : ViewModel() {

    private val voiceEngine = VoiceEngine(appContext)
    private var activeAgentJob: Job? = null

    val profileState: StateFlow<DataUiState<UserProfile?>> =
        repository.observeProfile(userId)
            .map<UserProfile?, DataUiState<UserProfile?>> { DataUiState.Success(it) }
            .catch { error ->
                val firestoreError = TapFlowRepository.findFirestoreException(error)
                if (firestoreError == null && error is CancellationException) throw error
                emit(DataUiState.Error((firestoreError ?: error).message ?: "Could not load profile."))
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, DataUiState.Loading)

    val memoriesState: StateFlow<DataUiState<List<MemoryItem>>> =
        repository.observeMemories(userId)
            .map<List<MemoryItem>, DataUiState<List<MemoryItem>>> { DataUiState.Success(it) }
            .catch { error ->
                val firestoreError = TapFlowRepository.findFirestoreException(error)
                if (firestoreError == null && error is CancellationException) throw error
                emit(DataUiState.Error((firestoreError ?: error).message ?: "Could not load memories."))
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, DataUiState.Loading)

    val lessonsState: StateFlow<DataUiState<List<MistakeLesson>>> =
        repository.observeLessons(userId)
            .map<List<MistakeLesson>, DataUiState<List<MistakeLesson>>> { DataUiState.Success(it) }
            .catch { error ->
                val firestoreError = TapFlowRepository.findFirestoreException(error)
                if (firestoreError == null && error is CancellationException) throw error
                emit(DataUiState.Error((firestoreError ?: error).message ?: "Could not load lessons."))
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, DataUiState.Loading)

    val messagesState: StateFlow<DataUiState<List<ChatMessage>>> =
        repository.observeMessages(userId)
            .map<List<ChatMessage>, DataUiState<List<ChatMessage>>> { DataUiState.Success(it) }
            .catch { error ->
                val firestoreError = TapFlowRepository.findFirestoreException(error)
                if (firestoreError == null && error is CancellationException) throw error
                emit(DataUiState.Error((firestoreError ?: error).message ?: "Could not load chat history."))
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, DataUiState.Loading)

    val agentState: StateFlow<AgentRuntimeState> = TapFlowAgentStateHolder.state

    private val _autoSpeak = MutableStateFlow(TapFlowPrefs.isAutoSpeak(appContext))
    val autoSpeak: StateFlow<Boolean> = _autoSpeak.asStateFlow()

    private val _liveVisionEnabled = MutableStateFlow(TapFlowPrefs.isLiveVisionEnabled(appContext))
    val liveVisionEnabled: StateFlow<Boolean> = _liveVisionEnabled.asStateFlow()

    private val _wakeWordEnabled = MutableStateFlow(TapFlowPrefs.isWakeWordEnabled(appContext))
    val wakeWordEnabled: StateFlow<Boolean> = _wakeWordEnabled.asStateFlow()

    private val _wakeWordTested = MutableStateFlow(TapFlowPrefs.isWakeWordTested(appContext))
    val wakeWordTested: StateFlow<Boolean> = _wakeWordTested.asStateFlow()

    private val _streamState = MutableStateFlow<ChatStreamState>(ChatStreamState.Idle)
    val streamState: StateFlow<ChatStreamState> = _streamState.asStateFlow()

    private val _feedbackBanner = MutableStateFlow<String?>(null)
    val feedbackBanner: StateFlow<String?> = _feedbackBanner.asStateFlow()

    private val _isLearning = MutableStateFlow(false)
    val isLearning: StateFlow<Boolean> = _isLearning.asStateFlow()

    private var lastUserPromptForRetry: String? = null

    init {
        val currentUser = Firebase.auth.currentUser
        if (currentUser != null && currentUser.uid == userId) {
            viewModelScope.launch {
                repository.ensureUserProfile(
                    displayName = currentUser.displayName.orEmpty(),
                    email = currentUser.email,
                )
            }
        }

        // Sync live voice listening / RMS / speaking state into shared overlay state holder
        viewModelScope.launch {
            combine(
                voiceEngine.isListening,
                voiceEngine.isSpeaking,
                voiceEngine.partialText,
                voiceEngine.rmsLevel,
            ) { listening, speaking, partial, rms ->
                Triple(listening to speaking, partial, rms)
            }.collect { (flags, partial, rms) ->
                val (listening, speaking) = flags
                TapFlowAgentStateHolder.update { cur ->
                    val nextPhase = when {
                        listening -> AgentPhase.LISTENING
                        speaking && cur.phase != AgentPhase.ACTING && cur.phase != AgentPhase.THINKING -> AgentPhase.SPEAKING
                        !listening && !speaking && (cur.phase == AgentPhase.LISTENING || cur.phase == AgentPhase.SPEAKING) -> AgentPhase.IDLE
                        else -> cur.phase
                    }
                    cur.copy(
                        phase = nextPhase,
                        liveTranscript = if (listening) partial else cur.liveTranscript,
                        voiceRms = if (listening) rms else 0f,
                    )
                }
            }
        }

        // Hook up commands coming from the floating overlay controller
        TapFlowAgentStateHolder.pendingCommandHandler = { cmd -> runScreenCommand(cmd) }
        TapFlowAgentStateHolder.pendingStopHandler = { stopActiveAgent() }
        TapFlowAgentStateHolder.pendingMicTriggerHandler = { toggleVoiceCommand() }

        // Keep local mirror synced with Firestore profile settings
        viewModelScope.launch {
            profileState.collect { state ->
                val p = (state as? DataUiState.Success)?.data ?: return@collect
                TapFlowPrefs.setAutoCaptureMemories(appContext, p.autoCaptureMemories)
                TapFlowPrefs.setAutoLearnMistakes(appContext, p.autoLearnMistakes)
            }
        }

        // Restore floating overlay if user had it enabled before background kill/restart
        if (TapFlowPrefs.isOverlayEnabled(appContext) &&
            Settings.canDrawOverlays(appContext) &&
            !TapFlowAgentStateHolder.state.value.isOverlayActive
        ) {
            FloatingControllerService.start(appContext)
        }
    }

    override fun onCleared() {
        TapFlowAgentStateHolder.pendingCommandHandler = null
        TapFlowAgentStateHolder.pendingStopHandler = null
        TapFlowAgentStateHolder.pendingMicTriggerHandler = null
        activeAgentJob?.cancel()
        voiceEngine.release()
        super.onCleared()
    }

    fun setAutoSpeak(enabled: Boolean) {
        TapFlowPrefs.setAutoSpeak(appContext, enabled)
        _autoSpeak.value = enabled
        if (!enabled) voiceEngine.stopSpeaking()
    }

    fun setLiveVisionEnabled(enabled: Boolean) {
        _liveVisionEnabled.value = enabled
        TapFlowAccessibilityBridge.setLiveVisionEnabled(appContext, enabled)
    }

    fun setSilenceConfirmMs(ms: Long) {
        TapFlowPrefs.setSilenceConfirmMs(appContext, ms)
    }

    fun setSpeechRate(rate: Float) {
        TapFlowPrefs.setSpeechRate(appContext, rate)
        voiceEngine.applySpeechRate(rate)
    }

    fun setWakeBeepEnabled(enabled: Boolean) {
        TapFlowPrefs.setWakeBeepEnabled(appContext, enabled)
    }

    fun setHapticsEnabled(enabled: Boolean) {
        TapFlowPrefs.setHapticsEnabled(appContext, enabled)
    }

    fun setOrbEdgeSnapEnabled(enabled: Boolean) {
        TapFlowPrefs.setOrbEdgeSnapEnabled(appContext, enabled)
    }

    fun setOrbSizeDp(sizeDp: Int) {
        TapFlowPrefs.setOrbSizeDp(appContext, sizeDp)
        FloatingControllerService.refreshSettings(appContext)
    }

    fun setAutoRecoverEnabled(enabled: Boolean) {
        TapFlowPrefs.setAutoRecoverEnabled(appContext, enabled)
    }

    fun setShowTapIndicator(enabled: Boolean) {
        TapFlowPrefs.setShowTapIndicator(appContext, enabled)
    }

    fun resetOrbPosition() {
        FloatingControllerService.resetOrbPosition(appContext)
        _feedbackBanner.value = "Floating orb position reset"
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        TapFlowPrefs.setWakeWordEnabled(appContext, enabled)
        _wakeWordEnabled.value = enabled
        if (enabled && Settings.canDrawOverlays(appContext)) {
            if (TapFlowAgentStateHolder.state.value.isOverlayActive) {
                FloatingControllerService.refreshWakeWord(appContext)
            } else {
                FloatingControllerService.start(appContext)
            }
        } else {
            FloatingControllerService.refreshWakeWord(appContext)
        }
    }

    fun startWakeWordTest(
        onLiveHeard: (String) -> Unit,
        onMatched: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        TapFlowAgentStateHolder.update { it.copy(isWakeWordTesting = true) }
        voiceEngine.startWakeWordTest(
            onLiveHeard = onLiveHeard,
            onMatched = { detected ->
                TapFlowAgentStateHolder.update { it.copy(isWakeWordTesting = false) }
                onMatched(detected.matchedPhrase)
            },
            onError = { err ->
                TapFlowAgentStateHolder.update { it.copy(isWakeWordTesting = false) }
                onError(err)
            },
        )
    }

    fun stopWakeWordTest() {
        TapFlowAgentStateHolder.update { it.copy(isWakeWordTesting = false) }
        voiceEngine.stopListening()
    }

    fun completeWakeWordTest() {
        TapFlowPrefs.setWakeWordTested(appContext, true)
        TapFlowPrefs.setWakeWordEnabled(appContext, true)
        _wakeWordTested.value = true
        _wakeWordEnabled.value = true
        if (Settings.canDrawOverlays(appContext)) {
            if (TapFlowAgentStateHolder.state.value.isOverlayActive) {
                FloatingControllerService.refreshWakeWord(appContext)
            } else {
                FloatingControllerService.start(appContext)
            }
        }
        _feedbackBanner.value = "Hey Flow wake word verified and enabled!"
    }

    fun speakText(text: String) {
        voiceEngine.speak(text, flush = true)
    }

    fun stopSpeaking() {
        voiceEngine.stopSpeaking()
    }

    fun toggleVoiceCommand() {
        if (voiceEngine.isListening.value) {
            voiceEngine.stopListening()
            return
        }
        if (activeAgentJob?.isActive == true) {
            stopActiveAgent()
            return
        }
        voiceEngine.startListening(
            onFinalResult = { spoken ->
                TapFlowAgentStateHolder.update { it.copy(liveTranscript = spoken) }
                runScreenCommand(spoken)
            },
            onError = { errMsg ->
                TapFlowAgentStateHolder.update { it.copy(phase = AgentPhase.ERROR, lastError = errMsg) }
                _feedbackBanner.value = errMsg
            },
        )
    }

    fun stopActiveAgent() {
        activeAgentJob?.cancel()
        activeAgentJob = null
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()
        TapFlowAgentStateHolder.update {
            it.copy(phase = AgentPhase.IDLE, lastError = null)
        }
    }

    fun runScreenCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return

        activeAgentJob?.cancel()
        voiceEngine.stopSpeaking()

        val memoriesSnapshot = currentMemories()
        val lessonsSnapshot = currentLessons()
        val profile = currentProfile()

        activeAgentJob = viewModelScope.launch {
            TapFlowAgentStateHolder.update {
                it.copy(
                    phase = AgentPhase.THINKING,
                    activeCommand = command,
                    liveTranscript = command,
                    lastError = null,
                    steps = emptyList(),
                )
            }

            // Log command to Talk history asynchronously so step 1 starts with zero delay
            val userMsgDeferred = viewModelScope.async {
                repository.addMessage(role = ChatRole.USER, content = command).getOrNull().orEmpty()
            }

            try {
                val outcome = agentRunner.runCommand(
                    context = appContext,
                    userCommand = command,
                    memories = memoriesSnapshot,
                    lessons = lessonsSnapshot,
                    onStepProgress = { _, allSteps ->
                        TapFlowAgentStateHolder.update {
                            it.copy(
                                phase = AgentPhase.ACTING,
                                steps = allSteps,
                            )
                        }
                    },
                    onSpokenPreview = { preview ->
                        TapFlowAgentStateHolder.update {
                            it.copy(lastSpokenReply = preview)
                        }
                    },
                )

                val summaryReply = outcome.finalSpokenReply.ifBlank { "Done." }
                TapFlowAgentStateHolder.update {
                    it.copy(
                        phase = if (_autoSpeak.value) AgentPhase.SPEAKING else AgentPhase.IDLE,
                        lastSpokenReply = summaryReply,
                        steps = outcome.steps,
                    )
                }

                // Speak reply immediately while saving history & learning in the background
                if (_autoSpeak.value) {
                    voiceEngine.speak(summaryReply, flush = true)
                }

                // Save agent reply into shared chat log
                val assistantText = buildString {
                    append(summaryReply)
                    val executedSteps = outcome.steps.filter {
                        it.actionType.name !in setOf("DONE", "ASK_USER", "CANNOT_DO")
                    }
                    if (executedSteps.isNotEmpty()) {
                        append("\n\nSteps executed:\n")
                        executedSteps.forEach { s ->
                            val mark = if (s.succeeded) "✓" else "✗"
                            append("$mark ${s.actionType.label}: ${s.detail}\n")
                        }
                    }
                }.trim()

                launch {
                    val userMsgId = userMsgDeferred.await()
                    repository.addMessage(role = ChatRole.ASSISTANT, content = assistantText)

                    // If an action failed repeatedly, automatically log a mistake lesson so TapFlow adapts
                    outcome.learnedFailureMistake?.let { (mistake, correction) ->
                        repository.addLesson(
                            mistake = mistake,
                            correction = correction,
                            category = LessonCategory.WORKFLOW,
                            severity = LessonSeverity.IMPORTANT,
                            source = LessonSource.AUTO,
                        )
                        _feedbackBanner.value = "Action failed — learned a lesson to avoid repeating it"
                    }

                    // Run auto-memory & mistake learning AFTER screen control so it never slows steps down
                    if (!outcome.wasFastLocalCommand &&
                        ((profile?.autoCaptureMemories ?: true) || (profile?.autoLearnMistakes ?: true))
                    ) {
                        runAutoLearning(
                            userMessageId = userMsgId,
                            userPrompt = command,
                            previousAssistant = currentMessages().lastOrNull { it.parsedRole == ChatRole.ASSISTANT }?.content,
                            existingMemories = memoriesSnapshot,
                            existingLessons = lessonsSnapshot,
                            captureMemories = profile?.autoCaptureMemories ?: true,
                            learnMistakes = profile?.autoLearnMistakes ?: true,
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Agent run timed out", e)
                val msg = "Action planning timed out. Please try again."
                TapFlowAgentStateHolder.update { it.copy(phase = AgentPhase.ERROR, lastError = msg) }
                if (_autoSpeak.value) voiceEngine.speak(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Agent run failed", e)
                val msg = e.localizedMessage ?: "Screen control failed."
                TapFlowAgentStateHolder.update { it.copy(phase = AgentPhase.ERROR, lastError = msg) }
                _feedbackBanner.value = msg
            }
        }
    }

    fun clearFeedbackBanner() {
        _feedbackBanner.value = null
    }

    fun dismissStreamError() {
        if (_streamState.value is ChatStreamState.Error) {
            _streamState.value = ChatStreamState.Idle
        }
    }

    private fun currentMemories(): List<MemoryItem> =
        (memoriesState.value as? DataUiState.Success)?.data.orEmpty()

    private fun currentLessons(): List<MistakeLesson> =
        (lessonsState.value as? DataUiState.Success)?.data.orEmpty()

    private fun currentMessages(): List<ChatMessage> =
        (messagesState.value as? DataUiState.Success)?.data.orEmpty()

    private fun currentProfile(): UserProfile? =
        (profileState.value as? DataUiState.Success)?.data

    private fun normalizeText(input: String): String =
        input.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    fun previewSystemPrompt(): String =
        aiEngine.buildSystemPrompt(currentMemories(), currentLessons())

    fun sendMessage(
        rawText: String,
        reuseExistingPendingUserMessage: Boolean = false,
        extraLessons: List<MistakeLesson> = emptyList(),
        runExtractor: Boolean = true,
    ) {
        val prompt = rawText.trim()
        if (prompt.isEmpty()) return
        if (_streamState.value is ChatStreamState.Thinking || _streamState.value is ChatStreamState.Streaming) {
            return
        }

        lastUserPromptForRetry = prompt
        val currentHistory = currentMessages()
        val lastMessage = currentHistory.lastOrNull()
        val canReuseLastUserMsg = reuseExistingPendingUserMessage &&
            lastMessage != null &&
            lastMessage.parsedRole == ChatRole.USER &&
            normalizeText(lastMessage.content) == normalizeText(prompt)

        val priorHistory = if (canReuseLastUserMsg) currentHistory.dropLast(1) else currentHistory
        val previousAssistant = priorHistory.lastOrNull { it.parsedRole == ChatRole.ASSISTANT }?.content
        val memoriesSnapshot = currentMemories()
        val lessonsSnapshot = (extraLessons + currentLessons())
            .distinctBy { "${normalizeText(it.mistake)}|${normalizeText(it.correction)}" }
        val profile = currentProfile()
        val shouldCaptureMemories = runExtractor && (profile?.autoCaptureMemories ?: true)
        val shouldLearnMistakes = runExtractor && (profile?.autoLearnMistakes ?: true)

        viewModelScope.launch {
            _streamState.value = ChatStreamState.Thinking

            val userMessageId = if (canReuseLastUserMsg) {
                lastMessage!!.id
            } else {
                val userSaveResult = repository.addMessage(role = ChatRole.USER, content = prompt)
                if (userSaveResult.isFailure) {
                    val msg = userSaveResult.exceptionOrNull()?.localizedMessage ?: "Failed to save message."
                    _streamState.value = ChatStreamState.Error(msg)
                    return@launch
                }
                userSaveResult.getOrNull().orEmpty()
            }

            if (shouldCaptureMemories || shouldLearnMistakes) {
                launch {
                    runAutoLearning(
                        userMessageId = userMessageId,
                        userPrompt = prompt,
                        previousAssistant = previousAssistant,
                        existingMemories = memoriesSnapshot,
                        existingLessons = lessonsSnapshot,
                        captureMemories = shouldCaptureMemories,
                        learnMistakes = shouldLearnMistakes,
                    )
                }
            }

            try {
                val activeMemoryIds = memoriesSnapshot.filter { it.active && it.id.isNotBlank() }.map { it.id }.take(10)
                val activeLessonIds = lessonsSnapshot.filter { it.active && it.id.isNotBlank() }.map { it.id }.take(10)

                val replyText = aiEngine.streamReply(
                    historyMessages = priorHistory,
                    userMessage = prompt,
                    memories = memoriesSnapshot,
                    lessons = lessonsSnapshot,
                    onPartialText = { partial ->
                        if (partial.isNotEmpty()) {
                            _streamState.value = ChatStreamState.Streaming(partial)
                        }
                    },
                )

                if (replyText.isBlank()) {
                    _streamState.value = ChatStreamState.Error("TapFlow returned an empty response. Please try again.")
                    return@launch
                }

                val saveAssistantResult = repository.addMessage(role = ChatRole.ASSISTANT, content = replyText)
                if (saveAssistantResult.isFailure) {
                    val err = saveAssistantResult.exceptionOrNull()?.localizedMessage
                        ?: "Could not save reply to cloud history."
                    _streamState.value = ChatStreamState.Error(
                        message = err,
                        unsavedReply = replyText,
                    )
                    return@launch
                }

                _streamState.value = ChatStreamState.Idle
                if (_autoSpeak.value) {
                    voiceEngine.speak(replyText, flush = true)
                }

                launch {
                    if (activeMemoryIds.isNotEmpty()) repository.incrementMemoryRecalls(activeMemoryIds)
                    if (activeLessonIds.isNotEmpty()) repository.incrementLessonApplied(activeLessonIds)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Chat generation timed out", e)
                _streamState.value = ChatStreamState.Error("Response timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Chat generation failed", e)
                _streamState.value = ChatStreamState.Error(
                    e.localizedMessage ?: "Could not reach TapFlow AI."
                )
            }
        }
    }

    fun retryLastMessage() {
        val last = lastUserPromptForRetry
            ?: currentMessages().lastOrNull { it.parsedRole == ChatRole.USER }?.content
        if (!last.isNullOrBlank()) {
            sendMessage(
                rawText = last,
                reuseExistingPendingUserMessage = true,
                runExtractor = false,
            )
        }
    }

    private suspend fun runAutoLearning(
        userMessageId: String,
        userPrompt: String,
        previousAssistant: String?,
        existingMemories: List<MemoryItem>,
        existingLessons: List<MistakeLesson>,
        captureMemories: Boolean,
        learnMistakes: Boolean,
    ) {
        _isLearning.value = true
        try {
            val insights = aiEngine.extractInsights(
                userMessage = userPrompt,
                previousAssistantMessage = previousAssistant,
                existingMemories = existingMemories,
                existingLessons = existingLessons,
                captureMemories = captureMemories,
                learnMistakes = learnMistakes,
            )

            val existingMemoryKeys = existingMemories.map { normalizeText(it.content) }.toMutableSet()
            val memoryLabels = mutableListOf<String>()
            insights.memories.forEach { draft ->
                val norm = normalizeText(draft.content)
                if (norm.isNotEmpty() && existingMemoryKeys.add(norm)) {
                    val saved = repository.addMemory(
                        content = draft.content,
                        category = draft.category,
                        source = MemorySource.AUTO,
                    )
                    if (saved.isSuccess) memoryLabels.add(draft.content)
                }
            }

            val lessonLabels = mutableListOf<String>()
            var reinforcedCount = 0
            insights.lessons.forEach { draft ->
                val normCorrection = normalizeText(draft.correction)
                val matchingLesson = existingLessons.firstOrNull {
                    it.id.isNotBlank() && normalizeText(it.correction) == normCorrection
                }
                if (matchingLesson != null) {
                    repository.incrementLessonApplied(listOf(matchingLesson.id))
                    reinforcedCount++
                    lessonLabels.add(draft.correction)
                } else {
                    val saved = repository.addLesson(
                        mistake = draft.mistake,
                        correction = draft.correction,
                        category = draft.category,
                        severity = draft.severity,
                        source = LessonSource.AUTO,
                    )
                    if (saved.isSuccess) lessonLabels.add(draft.correction)
                }
            }

            if (userMessageId.isNotBlank() && (memoryLabels.isNotEmpty() || lessonLabels.isNotEmpty())) {
                repository.attachMessageInsights(userMessageId, memoryLabels, lessonLabels)
                val summary = buildList {
                    if (memoryLabels.isNotEmpty()) {
                        add("Saved ${memoryLabels.size} ${if (memoryLabels.size == 1) "memory" else "memories"}")
                    }
                    val newLessonsCount = lessonLabels.size - reinforcedCount
                    if (newLessonsCount > 0) {
                        add("Learned $newLessonsCount ${if (newLessonsCount == 1) "rule" else "rules"}")
                    }
                    if (reinforcedCount > 0) {
                        add("Reinforced $reinforcedCount ${if (reinforcedCount == 1) "rule" else "rules"}")
                    }
                }.joinToString(" · ")
                if (summary.isNotEmpty()) _feedbackBanner.value = summary
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Auto-learning extraction failed", e)
        } finally {
            _isLearning.value = false
        }
    }

    fun pinUserMessageAsMemory(message: ChatMessage, category: MemoryCategory = MemoryCategory.FACT) {
        viewModelScope.launch {
            val normalized = normalizeText(message.content)
            if (currentMemories().any { normalizeText(it.content) == normalized }) {
                _feedbackBanner.value = "Already saved in Memory Vault"
                return@launch
            }
            val result = repository.addMemory(message.content, category, MemorySource.PINNED)
            if (result.isSuccess) {
                val updatedLabels = (message.capturedMemoryLabels + message.content.take(120)).distinct().take(10)
                if (message.id.isNotBlank()) {
                    repository.attachMessageInsights(message.id, updatedLabels, message.capturedLessonLabels)
                }
                _feedbackBanner.value = "Pinned to Memory Vault"
            } else {
                _feedbackBanner.value = result.exceptionOrNull()?.localizedMessage ?: "Could not save memory."
            }
        }
    }

    fun saveMemory(existingId: String?, content: String, category: MemoryCategory, active: Boolean = true) {
        viewModelScope.launch {
            val clean = content.trim()
            if (clean.isEmpty()) {
                _feedbackBanner.value = "Memory cannot be empty."
                return@launch
            }
            val result = if (existingId == null) {
                repository.addMemory(clean, category, MemorySource.MANUAL)
            } else {
                repository.updateMemory(existingId, clean, category, active).map { existingId }
            }
            _feedbackBanner.value = if (result.isSuccess) {
                if (existingId == null) "Memory saved" else "Memory updated"
            } else {
                result.exceptionOrNull()?.localizedMessage ?: "Could not save memory."
            }
        }
    }

    fun toggleMemoryActive(item: MemoryItem) {
        viewModelScope.launch {
            val result = repository.updateMemory(item.id, item.content, item.parsedCategory, !item.active)
            if (result.isFailure) {
                _feedbackBanner.value = result.exceptionOrNull()?.localizedMessage ?: "Could not update memory."
            }
        }
    }

    fun deleteMemory(memoryId: String) {
        viewModelScope.launch {
            val result = repository.deleteMemory(memoryId)
            _feedbackBanner.value = if (result.isSuccess) "Memory deleted" else "Could not delete memory."
        }
    }

    fun saveLesson(
        existingId: String?,
        mistake: String,
        correction: String,
        category: LessonCategory,
        severity: LessonSeverity,
        active: Boolean = true,
        flaggedMessageId: String? = null,
        regenerateReply: Boolean = false,
    ) {
        viewModelScope.launch {
            val cleanMistake = mistake.trim()
            val cleanCorrection = correction.trim()
            if (cleanMistake.isEmpty() || cleanCorrection.isEmpty()) {
                _feedbackBanner.value = "Both mistake and correction rule are required."
                return@launch
            }
            val source = if (flaggedMessageId != null) LessonSource.FLAGGED else LessonSource.MANUAL
            val result = if (existingId == null) {
                repository.addLesson(cleanMistake, cleanCorrection, category, severity, source)
            } else {
                repository.updateLesson(existingId, cleanMistake, cleanCorrection, category, severity, active)
                    .map { existingId }
            }
            if (result.isSuccess) {
                val savedId = result.getOrNull().orEmpty()
                if (!flaggedMessageId.isNullOrBlank()) {
                    repository.markMessageFlagged(flaggedMessageId, true)
                }
                _feedbackBanner.value = when {
                    regenerateReply -> "Rule learned — retrying with new guardrail…"
                    flaggedMessageId != null -> "Lesson learned — TapFlow won't repeat this mistake"
                    existingId == null -> "Mistake guardrail saved"
                    else -> "Lesson updated"
                }
                if (regenerateReply) {
                    val userPromptToRetry = currentMessages()
                        .lastOrNull { it.parsedRole == ChatRole.USER }?.content
                    if (!userPromptToRetry.isNullOrBlank()) {
                        val immediateLesson = MistakeLesson(
                            id = savedId,
                            userId = userId,
                            mistake = cleanMistake,
                            correction = cleanCorrection,
                            category = category.name,
                            severity = severity.name,
                            source = source.name,
                            active = true,
                            appliedCount = 0L,
                        )
                        sendMessage(
                            rawText = userPromptToRetry,
                            reuseExistingPendingUserMessage = false,
                            extraLessons = listOf(immediateLesson),
                            runExtractor = false,
                        )
                    }
                }
            } else {
                _feedbackBanner.value = result.exceptionOrNull()?.localizedMessage ?: "Could not save lesson."
            }
        }
    }

    fun toggleLessonActive(lesson: MistakeLesson) {
        viewModelScope.launch {
            val result = repository.updateLesson(
                lesson.id, lesson.mistake, lesson.correction, lesson.parsedCategory, lesson.parsedSeverity, !lesson.active
            )
            if (result.isFailure) {
                _feedbackBanner.value = result.exceptionOrNull()?.localizedMessage ?: "Could not update lesson."
            }
        }
    }

    fun deleteLesson(lessonId: String) {
        viewModelScope.launch {
            val result = repository.deleteLesson(lessonId)
            _feedbackBanner.value = if (result.isSuccess) "Lesson deleted" else "Could not delete lesson."
        }
    }

    fun updateLearningPreferences(autoCaptureMemories: Boolean, autoLearnMistakes: Boolean) {
        TapFlowPrefs.setAutoCaptureMemories(appContext, autoCaptureMemories)
        TapFlowPrefs.setAutoLearnMistakes(appContext, autoLearnMistakes)
        viewModelScope.launch {
            val result = repository.updateLearningPreferences(autoCaptureMemories, autoLearnMistakes)
            if (result.isFailure) {
                _feedbackBanner.value = result.exceptionOrNull()?.localizedMessage ?: "Could not save preferences."
            }
        }
    }

    fun clearChatHistory() {
        viewModelScope.launch {
            _streamState.value = ChatStreamState.Idle
            lastUserPromptForRetry = null
            val result = repository.clearChatHistory()
            _feedbackBanner.value = if (result.isSuccess) {
                "Chat cleared (memories & lessons preserved)"
            } else {
                result.exceptionOrNull()?.localizedMessage ?: "Could not clear chat."
            }
        }
    }
}
