package com.example.automation

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.core.TapFlowPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val TAG = "FloatingController"
private const val CHANNEL_ID = "tapflow_overlay_channel"
private const val NOTIFICATION_ID = 4102

class FloatingControllerService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var orbView: TapFlowOrbView? = null
    private var speechPillView: LinearLayout? = null
    private var statusText: TextView? = null

    private var orbParams: WindowManager.LayoutParams? = null
    private var speechPillParams: WindowManager.LayoutParams? = null

    private var wakeWordListener: WakeWordListener? = null
    private var isMicFgsActive = false
    private var lastRippleNonce = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val fgStarted = runCatching { startOverlayForeground(includeMicrophone = shouldUseMicFgs()) }
            .onFailure { Log.e(TAG, "Failed to enter foreground", it) }
            .isSuccess
        if (!fgStarted || !Settings.canDrawOverlays(this)) {
            TapFlowPrefs.setOverlayEnabled(this, false)
            stopSelf()
            return
        }
        windowManager = getSystemService(WindowManager::class.java)
        val viewsAdded = runCatching {
            createOrbOverlay()
            createSpeakingOnlyPill()
        }.onFailure {
            Log.e(TAG, "Failed to attach floating overlay window", it)
        }.isSuccess

        if (!viewsAdded) {
            removeViews()
            TapFlowPrefs.setOverlayEnabled(this, false)
            stopSelf()
            return
        }
        TapFlowAgentStateHolder.update { it.copy(isOverlayActive = true) }
        syncWakeWordListener()

        serviceScope.launch {
            TapFlowAgentStateHolder.state.collectLatest { state ->
                orbView?.updateState(
                    newPhase = state.phase,
                    isLiveVision = state.isLiveVisionActive,
                    isWakeListening = state.isWakeWordListening,
                )

                // Show the floating text pill ONLY while the user is actively speaking!
                if (state.phase == AgentPhase.LISTENING) {
                    statusText?.text = state.liveTranscript.ifBlank { "Listening…" }.take(120)
                    speechPillView?.visibility = View.VISIBLE
                } else {
                    speechPillView?.visibility = View.GONE
                }

                val shouldPauseWake = state.phase == AgentPhase.LISTENING ||
                    state.phase == AgentPhase.SPEAKING ||
                    state.isWakeWordTesting
                wakeWordListener?.setPaused(shouldPauseWake)
            }
        }

        serviceScope.launch {
            TapFlowAgentStateHolder.tapIndicator.collectLatest { event ->
                if (event == null || event.nonce == lastRippleNonce) return@collectLatest
                lastRippleNonce = event.nonce
                if (TapFlowPrefs.isShowTapIndicator(this@FloatingControllerService)) {
                    showTapRipple(event.xPx, event.yPx)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            TapFlowPrefs.setOverlayEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        TapFlowPrefs.setOverlayEnabled(this, true)
        when (intent?.action) {
            ACTION_REFRESH_WAKE_WORD -> {
                val wantMic = shouldUseMicFgs()
                if (wantMic != isMicFgsActive) {
                    runCatching { startOverlayForeground(includeMicrophone = wantMic) }
                        .onFailure { Log.w(TAG, "Could not update FGS microphone mode", it) }
                }
                syncWakeWordListener()
            }
            ACTION_REFRESH_SETTINGS -> {
                applyOrbSize()
                val wantMic = shouldUseMicFgs()
                if (wantMic != isMicFgsActive) {
                    runCatching { startOverlayForeground(includeMicrophone = wantMic) }
                        .onFailure { Log.w(TAG, "Could not update FGS microphone mode", it) }
                }
                syncWakeWordListener()
            }
            ACTION_RESET_ORB_POSITION -> {
                resetOrbPosition()
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        wakeWordListener?.stop()
        wakeWordListener = null
        TapFlowAgentStateHolder.update {
            it.copy(isOverlayActive = false, isWakeWordListening = false)
        }
        removeViews()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun shouldUseMicFgs(): Boolean =
        TapFlowPrefs.isWakeWordEnabled(this) &&
            TapFlowPrefs.isWakeWordTested(this) &&
            hasRecordAudioPermission()

    private fun syncWakeWordListener() {
        if (!shouldUseMicFgs()) {
            wakeWordListener?.stop()
            wakeWordListener = null
            TapFlowAgentStateHolder.update { it.copy(isWakeWordListening = false) }
            return
        }
        if (wakeWordListener == null) {
            wakeWordListener = WakeWordListener(
                context = this,
                onWakeDetected = { detected -> handleWakeDetected(detected) },
                onStateChanged = { listening ->
                    TapFlowAgentStateHolder.update { it.copy(isWakeWordListening = listening) }
                },
            )
        }
        wakeWordListener?.start()
    }

    private fun handleWakeDetected(detected: WakeDetectionResult) {
        if (TapFlowPrefs.isWakeBeepEnabled(this)) playWakeBeep()
        performHapticTick()

        if (detected.trailingCommand.isNotBlank()) {
            if (TapFlowAgentStateHolder.pendingCommandHandler != null) {
                TapFlowAgentStateHolder.submitCommandFromOverlay(detected.trailingCommand)
            } else {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(EXTRA_PENDING_COMMAND, detected.trailingCommand)
                )
            }
        } else {
            triggerVoiceListening()
        }
    }

    private fun triggerVoiceListening() {
        if (TapFlowAgentStateHolder.pendingMicTriggerHandler != null) {
            TapFlowAgentStateHolder.triggerVoiceFromOverlay()
        } else {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_TRIGGER_VOICE, true)
            )
        }
    }

    private fun openMainApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }

    private fun playWakeBeep() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            mainHandler.postDelayed({ runCatching { tone.release() } }, 240L)
        }
    }

    private fun performHapticTick() {
        if (!TapFlowPrefs.isHapticsEnabled(this)) return
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
            if (vibrator?.hasVibrator() == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(22L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(22L)
                }
            }
        }
    }

    private fun startOverlayForeground(includeMicrophone: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "TapFlow Floating Controller",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps the draggable TapFlow AI orb and optional Hey Flow wake word active."
            }
            manager?.createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        val contentText = if (includeMicrophone) {
            "Say \"Hey Flow\" or tap the orb. Long-press to open TapFlow."
        } else {
            "Tap the orb to speak. Long-press to open TapFlow."
        }

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tapflow)
            .setContentTitle("TapFlow Floating Controller")
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (includeMicrophone) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && includeMicrophone) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        isMicFgsActive = includeMicrophone
    }

    private fun overlayLayoutType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun currentScreenWidthPx(): Int {
        val wm = windowManager ?: return resources.displayMetrics.widthPixels
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds.width().coerceAtLeast(1)
        } else {
            resources.displayMetrics.widthPixels.coerceAtLeast(1)
        }
    }

    private fun currentScreenHeightPx(): Int {
        val wm = windowManager ?: return resources.displayMetrics.heightPixels
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds.height().coerceAtLeast(1)
        } else {
            resources.displayMetrics.heightPixels.coerceAtLeast(1)
        }
    }

    private fun applyOrbSize() {
        val orb = orbView ?: return
        val params = orbParams ?: return
        val sizePx = dp(TapFlowPrefs.getOrbSizeDp(this) + 12) // room for soft outer glow
        params.width = sizePx
        params.height = sizePx
        runCatching { windowManager?.updateViewLayout(orb, params) }
    }

    private fun resetOrbPosition() {
        val orb = orbView ?: return
        val params = orbParams ?: return
        TapFlowPrefs.clearOverlayPosition(this)
        params.x = dp(10)
        params.y = dp(240)
        runCatching { windowManager?.updateViewLayout(orb, params) }
        performHapticTick()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOrbOverlay() {
        val orb = TapFlowOrbView(this).apply {
            contentDescription = "TapFlow AI orb — tap to speak, long-press to open app, drag to move"
        }

        val sizePx = dp(TapFlowPrefs.getOrbSizeDp(this) + 12)
        val (savedX, savedY) = TapFlowPrefs.getOverlayPosition(this, dp(10), dp(240))
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longPressed = false

        val longPressRunnable = Runnable {
            if (!moved) {
                longPressed = true
                performHapticTick()
                orb.setPressedEffect(false)
                openMainApp()
            }
        }

        orb.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    longPressed = false
                    orb.setPressedEffect(true)
                    mainHandler.postDelayed(longPressRunnable, longPressTimeout)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (moved) {
                        val maxX = (currentScreenWidthPx() - params.width).coerceAtLeast(0)
                        val maxY = (currentScreenHeightPx() - params.height).coerceAtLeast(0)
                        params.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (startY + dy.toInt()).coerceIn(dp(24), maxY)
                        runCatching { windowManager?.updateViewLayout(orb, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    orb.setPressedEffect(false)
                    if (!moved && !longPressed && event.action == MotionEvent.ACTION_UP) {
                        performHapticTick()
                        val phase = TapFlowAgentStateHolder.state.value.phase
                        if (phase == AgentPhase.THINKING || phase == AgentPhase.ACTING) {
                            TapFlowAgentStateHolder.stopFromOverlay()
                        } else {
                            triggerVoiceListening()
                        }
                    } else if (moved) {
                        snapOrPersistOrbPosition(orb, params)
                    }
                    true
                }

                else -> false
            }
        }

        orbView = orb
        orbParams = params
        windowManager?.addView(orb, params)
    }

    private fun snapOrPersistOrbPosition(orb: View, params: WindowManager.LayoutParams) {
        if (!TapFlowPrefs.isOrbEdgeSnapEnabled(this)) {
            TapFlowPrefs.setOverlayPosition(this, params.x, params.y)
            return
        }
        val screenW = currentScreenWidthPx()
        val margin = dp(6)
        val centerX = params.x + params.width / 2
        val targetX = if (centerX < screenW / 2) {
            margin
        } else {
            (screenW - params.width - margin).coerceAtLeast(margin)
        }
        val startX = params.x
        ValueAnimator.ofInt(startX, targetX).apply {
            duration = 190L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                runCatching { windowManager?.updateViewLayout(orb, params) }
            }
            start()
        }
        TapFlowPrefs.setOverlayPosition(this, targetX, params.y)
    }

    /**
     * Minimal dark-glass live speech pill shown ONLY while the user is actively speaking.
     * Hidden completely during idle, thinking, acting, and speaking states.
     */
    private fun createSpeakingOnlyPill() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(6), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#E80B151C"))
                setStroke(dp(1), Color.parseColor("#885EEAD4"))
            }
            visibility = View.GONE
            elevation = dp(12).toFloat()
        }

        val liveDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FFFB923C"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(10)
            }
        }

        val status = TextView(this).apply {
            text = "Listening…"
            setTextColor(Color.WHITE)
            textSize = 13.5f
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        }
        statusText = status

        val doneBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_play)
            setColorFilter(Color.parseColor("#5EEAD4"))
            background = null
            contentDescription = "Confirm command now"
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnClickListener {
                performHapticTick()
                triggerVoiceListening()
            }
        }

        container.addView(liveDot)
        container.addView(status)
        container.addView(doneBtn)

        val params = WindowManager.LayoutParams(
            dp(280),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(68)
        }

        speechPillView = container
        speechPillParams = params
        windowManager?.addView(container, params)
    }

    private fun showTapRipple(xPx: Float, yPx: Float) {
        val wm = windowManager ?: return
        val sizePx = dp(64)
        val ripple = TapRippleView(this)
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (xPx - sizePx / 2f).toInt()
            y = (yPx - sizePx / 2f).toInt()
        }
        val added = runCatching { wm.addView(ripple, params) }.isSuccess
        if (!added) return
        ripple.play {
            runCatching { wm.removeView(ripple) }
        }
    }

    private fun removeViews() {
        orbView?.let { runCatching { windowManager?.removeView(it) } }
        speechPillView?.let { runCatching { windowManager?.removeView(it) } }
        orbView = null
        speechPillView = null
    }

    companion object {
        const val EXTRA_TRIGGER_VOICE = "extra_trigger_voice"
        const val EXTRA_PENDING_COMMAND = "extra_pending_command"
        const val ACTION_REFRESH_WAKE_WORD = "com.example.action.REFRESH_WAKE_WORD"
        const val ACTION_REFRESH_SETTINGS = "com.example.action.REFRESH_SETTINGS"
        const val ACTION_RESET_ORB_POSITION = "com.example.action.RESET_ORB_POSITION"

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            TapFlowPrefs.setOverlayEnabled(context, true)
            val intent = Intent(context, FloatingControllerService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun refreshWakeWord(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            if (!TapFlowAgentStateHolder.state.value.isOverlayActive &&
                !TapFlowPrefs.isWakeWordEnabled(context)
            ) return
            val intent = Intent(context, FloatingControllerService::class.java).apply {
                action = ACTION_REFRESH_WAKE_WORD
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun refreshSettings(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            if (!TapFlowAgentStateHolder.state.value.isOverlayActive) return
            val intent = Intent(context, FloatingControllerService::class.java).apply {
                action = ACTION_REFRESH_SETTINGS
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun resetOrbPosition(context: Context) {
            TapFlowPrefs.clearOverlayPosition(context)
            if (!Settings.canDrawOverlays(context)) return
            if (!TapFlowAgentStateHolder.state.value.isOverlayActive) return
            val intent = Intent(context, FloatingControllerService::class.java).apply {
                action = ACTION_RESET_ORB_POSITION
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            TapFlowPrefs.setOverlayEnabled(context, false)
            context.stopService(Intent(context, FloatingControllerService::class.java))
        }
    }
}
