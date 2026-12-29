package com.example.automation

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

private const val WAKE_TAG = "TapFlowWakeWord"

data class WakeDetectionResult(
    val matchedPhrase: String,
    val trailingCommand: String,
)

/**
 * Tolerant matcher for "Hey Flow" across common Android SpeechRecognizer transcriptions
 * (e.g. "hey flow", "hey flo", "hay flow", "ok flow", "hi flow", "hey glow", "a flow").
 */
object WakeWordMatcher {

    private val WAKE_PATTERNS = listOf(
        Regex("^(?:hey|hay|hi|he|a|ok|okay|yo|hello)[,\\s]+(?:flow|flo|floo|fro|frow|glow|slow|floor|low|floe|flowe|flown)\\b[,\\s]*(.*)$", RegexOption.IGNORE_CASE),
        Regex("^(?:heyflow|hayflow|heyflo|okflow|okayflow)\\b[,\\s]*(.*)$", RegexOption.IGNORE_CASE),
        Regex(".*\\b(?:hey|hay|hi|ok|okay)[,\\s]+(?:flow|flo|floo|glow|floor|low|floe)\\b[,\\s]*(.*)$", RegexOption.IGNORE_CASE),
    )

    fun detect(rawTranscript: String): WakeDetectionResult? {
        val clean = rawTranscript.trim()
        if (clean.isEmpty()) return null
        for (pattern in WAKE_PATTERNS) {
            val match = pattern.find(clean) ?: continue
            val trailing = match.groupValues.getOrNull(1)?.trim().orEmpty()
                .trimStart(',', '.', ':', '-', ' ')
            return WakeDetectionResult(
                matchedPhrase = clean,
                trailingCommand = trailing,
            )
        }
        return null
    }
}

/**
 * Lightweight main-thread continuous wake-word listener for FloatingControllerService.
 * Uses Android's built-in SpeechRecognizer with short restart loops and automatic backoff
 * so it can listen for "Hey Flow" over any app or game without locking up the microphone.
 */
class WakeWordListener(
    private val context: Context,
    private val onWakeDetected: (WakeDetectionResult) -> Unit,
    private val onStateChanged: (Boolean) -> Unit = {},
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var wantRunning = false
    private var isPaused = false
    private var lastTriggerMs = 0L
    private var consecutiveErrors = 0

    private val restartRunnable = Runnable {
        if (wantRunning && !isPaused) {
            startCycle()
        }
    }

    fun start() {
        mainHandler.post {
            wantRunning = true
            isPaused = false
            consecutiveErrors = 0
            startCycle()
        }
    }

    fun setPaused(paused: Boolean) {
        mainHandler.post {
            if (isPaused == paused) return@post
            isPaused = paused
            mainHandler.removeCallbacks(restartRunnable)
            if (paused) {
                destroyRecognizer()
                onStateChanged(false)
            } else if (wantRunning) {
                scheduleRestart(350L)
            }
        }
    }

    fun stop() {
        mainHandler.post {
            wantRunning = false
            isPaused = false
            mainHandler.removeCallbacks(restartRunnable)
            destroyRecognizer()
            onStateChanged(false)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        if (wantRunning && !isPaused) {
            mainHandler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun destroyRecognizer() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun startCycle() {
        if (!wantRunning || isPaused) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStateChanged(false)
            return
        }

        if (recognizer == null) {
            recognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
            }.onFailure {
                Log.w(WAKE_TAG, "Failed to create wake SpeechRecognizer", it)
            }.getOrNull()
        }
        val sr = recognizer ?: run {
            scheduleRestart(2000L)
            return
        }

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                consecutiveErrors = 0
                onStateChanged(true)
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                onStateChanged(false)
                if (!wantRunning || isPaused) return
                when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        wantRunning = false
                        destroyRecognizer()
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_AUDIO -> {
                        consecutiveErrors++
                        destroyRecognizer()
                        scheduleRestart((800L * consecutiveErrors.coerceAtMost(4)))
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                        consecutiveErrors++
                        scheduleRestart(1800L)
                    }
                    else -> {
                        // NO_MATCH / SPEECH_TIMEOUT are expected during quiet background listening
                        consecutiveErrors = 0
                        scheduleRestart(280L)
                    }
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val candidates = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                for (text in candidates) {
                    val detected = WakeWordMatcher.detect(text) ?: continue
                    val now = System.currentTimeMillis()
                    if (now - lastTriggerMs < 2200L) return
                    // Wait slightly if user is still speaking a trailing command in the same breath;
                    // if no trailing words yet, wait briefly for onResults or trigger fast on partial.
                    if (detected.trailingCommand.isEmpty()) {
                        lastTriggerMs = now
                        onStateChanged(false)
                        destroyRecognizer()
                        onWakeDetected(detected)
                        return
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                onStateChanged(false)
                if (!wantRunning || isPaused) return
                val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val now = System.currentTimeMillis()
                for (text in candidates) {
                    val detected = WakeWordMatcher.detect(text)
                    if (detected != null && now - lastTriggerMs >= 2200L) {
                        lastTriggerMs = now
                        destroyRecognizer()
                        onWakeDetected(detected)
                        return
                    }
                }
                scheduleRestart(250L)
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }
        runCatching {
            sr.startListening(intent)
        }.onFailure {
            Log.w(WAKE_TAG, "Wake startListening failed", it)
            destroyRecognizer()
            scheduleRestart(1200L)
        }
    }
}
