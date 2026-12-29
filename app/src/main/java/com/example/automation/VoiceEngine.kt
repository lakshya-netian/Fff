package com.example.automation

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.core.TapFlowPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

private const val TAG = "TapFlowVoiceEngine"

// Wait this long after the user's last spoken words before confirming the command
// so natural breaths or mid-sentence pauses never cut the user off early.
private const val CONFIRM_SILENCE_MS = 2000L

class VoiceEngine(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechRecognizer: SpeechRecognizer? = null

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    // Multi-segment command stitching state
    private var commandModeActive = false
    private var accumulatedSegments = mutableListOf<String>()
    private var activePartial = ""
    private var activeFinalCallback: ((String) -> Unit)? = null
    private var activeErrorCallback: ((String) -> Unit)? = null
    private var restartRetries = 0
    private var inWakeTestMode = false

    private val confirmRunnable = Runnable {
        confirmCommandNow()
    }

    private val restartSegmentRunnable = Runnable {
        if (commandModeActive && !inWakeTestMode) {
            startSingleRecognitionSegment()
        }
    }

    init {
        initTts()
    }

    private fun initTts() {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale.getDefault())
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                tts?.setSpeechRate(TapFlowPrefs.getSpeechRate(context))
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _isSpeaking.value = true
                    }

                    override fun onDone(utteranceId: String?) {
                        _isSpeaking.value = false
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        _isSpeaking.value = false
                    }
                })
            } else {
                Log.w(TAG, "TTS initialization failed: $status")
            }
        }
    }

    fun applySpeechRate(rate: Float) {
        if (ttsReady) {
            tts?.setSpeechRate(rate.coerceIn(0.8f, 1.5f))
        }
    }

    fun speak(text: String, flush: Boolean = true) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (!ttsReady) {
            Log.w(TAG, "TTS not ready yet")
            return
        }
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(clean.take(1200), mode, null, UUID.randomUUID().toString())
    }

    fun stopSpeaking() {
        tts?.stop()
        _isSpeaking.value = false
    }

    fun isRecognitionAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    private fun combinedTranscript(): String {
        val parts = buildList {
            addAll(accumulatedSegments)
            if (activePartial.isNotBlank()) add(activePartial.trim())
        }
        return parts.joinToString(" ").replace(Regex("\\s+"), " ").trim()
    }

    private fun scheduleConfirmTimer(delayMs: Long = TapFlowPrefs.getSilenceConfirmMs(context)) {
        mainHandler.removeCallbacks(confirmRunnable)
        mainHandler.postDelayed(confirmRunnable, delayMs)
    }

    private fun cancelTimers() {
        mainHandler.removeCallbacks(confirmRunnable)
        mainHandler.removeCallbacks(restartSegmentRunnable)
    }

    private fun destroyRecognizer() {
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        if (speechRecognizer == null) {
            speechRecognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
            }.onFailure {
                Log.w(TAG, "Failed to create SpeechRecognizer", it)
            }.getOrNull()
        }
        return speechRecognizer
    }

    private fun confirmCommandNow() {
        if (!commandModeActive) return
        val full = combinedTranscript()
        val finalCb = activeFinalCallback
        val errorCb = activeErrorCallback

        commandModeActive = false
        cancelTimers()
        accumulatedSegments.clear()
        activePartial = ""
        activeFinalCallback = null
        activeErrorCallback = null
        _isListening.value = false
        _rmsLevel.value = 0f
        _partialText.value = ""
        destroyRecognizer()

        if (full.isNotEmpty()) {
            finalCb?.invoke(full)
        } else {
            errorCb?.invoke("Didn't catch any words. Tap to try again.")
        }
    }

    /**
     * Listens patiently across mid-sentence pauses and stitches multiple speech segments
     * together. Only confirms and runs the command after [CONFIRM_SILENCE_MS] of true silence
     * or when the user taps to confirm immediately via [stopListening].
     */
    fun startListening(
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        mainHandler.post {
            stopSpeaking()
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onError("Live speech recognition isn't available on this device.")
                return@post
            }

            inWakeTestMode = false
            commandModeActive = true
            cancelTimers()
            accumulatedSegments.clear()
            activePartial = ""
            restartRetries = 0
            activeFinalCallback = onFinalResult
            activeErrorCallback = onError
            _isListening.value = true
            _partialText.value = ""
            _rmsLevel.value = 0f

            startSingleRecognitionSegment()
        }
    }

    private fun startSingleRecognitionSegment() {
        if (!commandModeActive || inWakeTestMode) return
        val sr = ensureRecognizer() ?: run {
            val cb = activeErrorCallback
            commandModeActive = false
            _isListening.value = false
            cb?.invoke("Could not start voice listener.")
            return
        }

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!commandModeActive) return
                _isListening.value = true
                // Keep previously stitched text visible while listening for continuation
                _partialText.value = combinedTranscript()
            }

            override fun onBeginningOfSpeech() {
                if (!commandModeActive) return
                // User started speaking again — cancel auto-confirm countdown!
                mainHandler.removeCallbacks(confirmRunnable)
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (!commandModeActive) return
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                _rmsLevel.value = normalized
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                // Do NOT mark listening finished yet — wait for silence confirmation timer
                _rmsLevel.value = 0f
            }

            override fun onError(error: Int) {
                if (!commandModeActive) return
                _rmsLevel.value = 0f
                val haveWords = combinedTranscript().isNotEmpty()
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        if (haveWords) {
                            // User stopped speaking after saying something — confirm now!
                            confirmCommandNow()
                        } else if (restartRetries < 2) {
                            // Give user a longer initial window to start speaking
                            restartRetries++
                            mainHandler.postDelayed(restartSegmentRunnable, 220L)
                        } else {
                            confirmCommandNow()
                        }
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_CLIENT -> {
                        if (haveWords) {
                            scheduleConfirmTimer(1200L)
                        } else if (restartRetries < 2) {
                            restartRetries++
                            destroyRecognizer()
                            mainHandler.postDelayed(restartSegmentRunnable, 350L)
                        } else {
                            failCommand("Voice listener was busy. Try again.")
                        }
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> failCommand("Microphone permission is required.")
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                        if (haveWords) confirmCommandNow()
                        else failCommand("Network needed for speech recognition.")
                    }
                    SpeechRecognizer.ERROR_AUDIO -> {
                        if (haveWords) confirmCommandNow()
                        else failCommand("Audio recording error.")
                    }
                    else -> {
                        if (haveWords) confirmCommandNow()
                        else failCommand("Voice input stopped (code $error).")
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                if (!commandModeActive) return
                _rmsLevel.value = 0f
                val segment = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()

                if (segment.isNotEmpty()) {
                    accumulatedSegments.add(segment)
                    activePartial = ""
                    restartRetries = 0
                    _partialText.value = combinedTranscript()
                    // Give the user their configured silence window to continue speaking before confirming
                    scheduleConfirmTimer(TapFlowPrefs.getSilenceConfirmMs(context))
                    mainHandler.postDelayed(restartSegmentRunnable, 120L)
                } else if (combinedTranscript().isNotEmpty()) {
                    scheduleConfirmTimer(900L)
                } else if (restartRetries < 2) {
                    restartRetries++
                    mainHandler.postDelayed(restartSegmentRunnable, 220L)
                } else {
                    confirmCommandNow()
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (!commandModeActive) return
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    activePartial = text
                    _partialText.value = combinedTranscript()
                    // Cancel countdown while words are actively changing
                    mainHandler.removeCallbacks(confirmRunnable)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            val silenceMs = TapFlowPrefs.getSilenceConfirmMs(context)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 5000L)
        }
        runCatching {
            sr.startListening(intent)
        }.onFailure {
            if (combinedTranscript().isNotEmpty()) {
                confirmCommandNow()
            } else {
                failCommand(it.localizedMessage ?: "Could not start voice listener.")
            }
        }
    }

    private fun failCommand(message: String) {
        val cb = activeErrorCallback
        commandModeActive = false
        cancelTimers()
        accumulatedSegments.clear()
        activePartial = ""
        activeFinalCallback = null
        activeErrorCallback = null
        _isListening.value = false
        _rmsLevel.value = 0f
        _partialText.value = ""
        destroyRecognizer()
        cb?.invoke(message)
    }

    /**
     * Runs a focused calibration test listening specifically for "Hey Flow" and reporting
     * exact live words heard so the user can verify their phone hears the wake phrase.
     */
    fun startWakeWordTest(
        onLiveHeard: (String) -> Unit,
        onMatched: (WakeDetectionResult) -> Unit,
        onError: (String) -> Unit,
    ) {
        mainHandler.post {
            stopSpeaking()
            commandModeActive = false
            cancelTimers()
            inWakeTestMode = true
            destroyRecognizer()

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                inWakeTestMode = false
                onError("Speech recognition isn't available on this device.")
                return@post
            }

            val sr = ensureRecognizer() ?: run {
                inWakeTestMode = false
                onError("Could not start microphone test.")
                return@post
            }

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _isListening.value = true
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    _rmsLevel.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    _rmsLevel.value = 0f
                }

                override fun onError(error: Int) {
                    if (!inWakeTestMode) return
                    inWakeTestMode = false
                    _isListening.value = false
                    _rmsLevel.value = 0f
                    destroyRecognizer()
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                        SpeechRecognizer.ERROR_NO_MATCH -> "No match heard. Try saying \"Hey Flow\" clearly."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't hear anything. Tap Test again and say \"Hey Flow\"."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network needed for speech test."
                        else -> "Test stopped (code $error). Try again."
                    }
                    onError(msg)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!inWakeTestMode) return
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (text.isNotEmpty()) {
                        onLiveHeard(text)
                        val matched = WakeWordMatcher.detect(text)
                        if (matched != null) {
                            inWakeTestMode = false
                            _isListening.value = false
                            _rmsLevel.value = 0f
                            destroyRecognizer()
                            onMatched(matched)
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (!inWakeTestMode) return
                    inWakeTestMode = false
                    _isListening.value = false
                    _rmsLevel.value = 0f
                    val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    destroyRecognizer()
                    for (cand in candidates) {
                        val matched = WakeWordMatcher.detect(cand)
                        if (matched != null) {
                            onMatched(matched)
                            return
                        }
                    }
                    val best = candidates.firstOrNull()?.trim().orEmpty()
                    if (best.isNotEmpty()) {
                        onError("Heard \"$best\" instead of \"Hey Flow\". Tap Retry and speak clearly.")
                    } else {
                        onError("Didn't catch \"Hey Flow\". Tap Retry and try again.")
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            }
            runCatching { sr.startListening(intent) }.onFailure {
                inWakeTestMode = false
                _isListening.value = false
                onError(it.localizedMessage ?: "Could not start wake word test.")
            }
        }
    }

    /**
     * Stops listening cleanly: if the user already spoke words in command mode,
     * confirms and runs them right away instead of throwing them away.
     */
    fun stopListening() {
        mainHandler.post {
            if (inWakeTestMode) {
                inWakeTestMode = false
                _isListening.value = false
                _rmsLevel.value = 0f
                destroyRecognizer()
                return@post
            }
            if (commandModeActive) {
                if (combinedTranscript().isNotEmpty()) {
                    confirmCommandNow()
                } else {
                    commandModeActive = false
                    cancelTimers()
                    activeFinalCallback = null
                    activeErrorCallback = null
                    _isListening.value = false
                    _rmsLevel.value = 0f
                    _partialText.value = ""
                    destroyRecognizer()
                }
            } else {
                _isListening.value = false
                _rmsLevel.value = 0f
                destroyRecognizer()
            }
        }
    }

    fun release() {
        mainHandler.post {
            commandModeActive = false
            inWakeTestMode = false
            cancelTimers()
            destroyRecognizer()
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
    }
}
