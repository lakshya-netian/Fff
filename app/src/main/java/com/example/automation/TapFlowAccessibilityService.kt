package com.example.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import kotlin.math.max
import kotlin.math.roundToInt
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.core.TapFlowPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val TAG = "TapFlowAccessibility"

object TapFlowAccessibilityBridge {
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _screenEventSeq = MutableStateFlow(0L)
    private val _lastFrameAtMs = MutableStateFlow(0L)
    val lastFrameAtMs: StateFlow<Long> = _lastFrameAtMs.asStateFlow()

    private val frameLock = Any()
    private var latestFrame: Bitmap? = null
    private var latestFrameTimestampMs: Long = 0L

    @Volatile
    private var frameInvalidatedAtMs: Long = 0L

    @Volatile
    private var serviceRef: TapFlowAccessibilityService? = null

    internal fun attach(service: TapFlowAccessibilityService) {
        if (serviceRef !== service || !_isConnected.value) {
            serviceRef = service
            _isConnected.value = true
            Log.d(TAG, "TapFlow AccessibilityService attached and bound")
        }
        val canVision = service.hasScreenshotCapability()
        val liveOn = canVision && TapFlowPrefs.isLiveVisionEnabled(service)
        TapFlowAgentStateHolder.update {
            it.copy(
                liveVisionAvailable = canVision,
                isLiveVisionActive = liveOn,
            )
        }
    }

    internal fun detach(service: TapFlowAccessibilityService) {
        if (serviceRef === service) {
            serviceRef = null
            _isConnected.value = false
            clearLatestFrame()
            TapFlowAgentStateHolder.update {
                it.copy(isLiveVisionActive = false, liveVisionAvailable = false)
            }
            Log.d(TAG, "TapFlow AccessibilityService detached")
        }
    }

    internal fun storeLiveFrame(bitmap: Bitmap, capturedAtMs: Long = System.currentTimeMillis()) {
        val copyForBuffer = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return
        val old: Bitmap?
        synchronized(frameLock) {
            old = latestFrame
            latestFrame = copyForBuffer
            latestFrameTimestampMs = capturedAtMs
        }
        if (old != null && old !== copyForBuffer && !old.isRecycled) {
            old.recycle()
        }
        _lastFrameAtMs.value = capturedAtMs
    }

    fun invalidateLatestFrame() {
        frameInvalidatedAtMs = System.currentTimeMillis()
    }

    private fun clearLatestFrame() {
        val old: Bitmap?
        synchronized(frameLock) {
            old = latestFrame
            latestFrame = null
            latestFrameTimestampMs = 0L
        }
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
        _lastFrameAtMs.value = 0L
    }

    private fun copyFreshBufferedFrame(maxAgeMs: Long): Bitmap? {
        val now = System.currentTimeMillis()
        synchronized(frameLock) {
            val frame = latestFrame ?: return null
            if (frame.isRecycled) return null
            if (latestFrameTimestampMs < frameInvalidatedAtMs) return null
            if (now - latestFrameTimestampMs > maxAgeMs) return null
            return runCatching { frame.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        }
    }

    fun setLiveVisionEnabled(context: Context, enabled: Boolean) {
        TapFlowPrefs.setLiveVisionEnabled(context, enabled)
        val service = serviceRef
        if (service != null) {
            service.updateLiveVisionLoop(enabled)
        } else {
            clearLatestFrame()
            TapFlowAgentStateHolder.update { it.copy(isLiveVisionActive = false) }
        }
    }

    internal fun notifyScreenChanged() {
        _screenEventSeq.value = _screenEventSeq.value + 1L
    }

    fun currentEventSeq(): Long = _screenEventSeq.value

    /**
     * Checks Android system Settings to distinguish between:
     * 1) Never enabled in Settings
     * 2) Enabled in Settings, but Android hasn't bound the service yet (e.g. after reinstall/update or restricted settings)
     * 3) Enabled AND actively bound ([isConnected] == true)
     */
    fun isEnabledInSettings(context: Context): Boolean {
        val targetComponent = ComponentName(context, TapFlowAccessibilityService::class.java)
        val expectedFull = targetComponent.flattenToString()
        val expectedShort = targetComponent.flattenToShortString()

        // Check via AccessibilityManager first
        val am = context.getSystemService(AccessibilityManager::class.java)
        if (am != null) {
            val enabledList = runCatching {
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            }.getOrDefault(emptyList())
            val found = enabledList.any { info ->
                val svcInfo = info.resolveInfo?.serviceInfo ?: return@any false
                svcInfo.packageName == context.packageName &&
                    svcInfo.name == TapFlowAccessibilityService::class.java.name
            }
            if (found) return true
        }

        // Fallback to Settings.Secure string (catches OEM quirks and early startup)
        val raw = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(raw)
        while (splitter.hasNext()) {
            val entry = splitter.next()
            if (entry.equals(expectedFull, ignoreCase = true) ||
                entry.equals(expectedShort, ignoreCase = true) ||
                (entry.contains(context.packageName, ignoreCase = true) &&
                    entry.contains(TapFlowAccessibilityService::class.java.simpleName, ignoreCase = true))
            ) {
                return true
            }
        }
        return false
    }

    suspend fun waitForConnection(timeoutMs: Long = 600L): Boolean {
        if (_isConnected.value && serviceRef != null) return true
        return withTimeoutOrNull(timeoutMs) {
            _isConnected.first { it && serviceRef != null }
        } != null
    }

    suspend fun waitForScreenChange(previousSeq: Long, minDelayMs: Long = 30L, maxWaitMs: Long = 200L, settleMs: Long = 20L) {
        if (minDelayMs > 0L) delay(minDelayMs)
        val remaining = (maxWaitMs - minDelayMs).coerceAtLeast(0L)
        if (remaining > 0L && _screenEventSeq.value == previousSeq) {
            withTimeoutOrNull(remaining) {
                _screenEventSeq.first { it > previousSeq }
            }
            if (settleMs > 0L) delay(settleMs)
        }
    }

    fun getCurrentPackage(): String = serviceRef?.currentForegroundPackage().orEmpty()

    fun readScreenSnapshot(): ScreenSnapshot? = serviceRef?.captureScreenSnapshot()

    /**
     * Returns an instant RAM copy of the continuously watched live frame if fresh,
     * otherwise captures a new scaled frame (max 720px long edge) directly in memory.
     * Nothing is ever saved to phone storage or Gallery.
     */
    suspend fun copyLatestOrCaptureFrame(maxLongEdgePx: Int = 720, maxAgeMs: Long = 1200L): Bitmap? {
        val service = serviceRef ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        // Instant 0ms reuse when live continuous vision already holds a fresh frame
        copyFreshBufferedFrame(maxAgeMs)?.let { return it }

        val first = service.takeScaledScreenshot(maxLongEdgePx)
        if (first != null) {
            storeLiveFrame(first)
            return first
        }
        // Retry once quickly if Android throttled back-to-back captures
        delay(280L)
        val retry = service.takeScaledScreenshot(maxLongEdgePx)
        if (retry != null) {
            storeLiveFrame(retry)
        }
        return retry
    }

    fun runDiagnostic(context: Context): ActionResult {
        val service = serviceRef
        val enabled = isEnabledInSettings(context)
        if (service == null) {
            return if (enabled) {
                ActionResult(
                    succeeded = false,
                    detail = "Enabled in Settings, but Android hasn't connected the service yet. Toggle TapFlow Screen Control OFF and back ON in Accessibility Settings.",
                )
            } else {
                ActionResult(
                    succeeded = false,
                    detail = "TapFlow Screen Control is turned off in Android Accessibility Settings.",
                )
            }
        }
        val snap = service.captureScreenSnapshot()
        return if (snap.elements.isNotEmpty()) {
            ActionResult(
                succeeded = true,
                detail = "Working — reading ${snap.elements.size} controls on ${snap.packageName.substringAfterLast('.').ifBlank { "screen" }}.",
            )
        } else {
            ActionResult(
                succeeded = true,
                detail = "Connected to Android Accessibility. Ready for taps, swipes & global actions.",
            )
        }
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun openAppInfoSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    suspend fun executeDecision(context: Context, decision: AgentDecision): ActionResult {
        val service = serviceRef
        return when (decision.actionType) {
            AgentActionType.OPEN_APP -> openAppByName(context, decision.targetText)
            AgentActionType.GLOBAL_HOME -> performGlobalOrFail(context, service, AccessibilityService.GLOBAL_ACTION_HOME, "Home")
            AgentActionType.GLOBAL_BACK -> performGlobalOrFail(context, service, AccessibilityService.GLOBAL_ACTION_BACK, "Back")
            AgentActionType.GLOBAL_RECENTS -> performGlobalOrFail(context, service, AccessibilityService.GLOBAL_ACTION_RECENTS, "Recents")
            AgentActionType.OPEN_NOTIFICATIONS -> performGlobalOrFail(context, service, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Notifications")
            AgentActionType.OPEN_QUICK_SETTINGS -> performGlobalOrFail(context, service, AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "Quick settings")
            AgentActionType.TAP_TEXT -> {
                if (service == null) return notConnectedResult(context)
                service.tapNodeByQuery(decision.targetText)
            }
            AgentActionType.TAP_XY -> {
                if (service == null) return notConnectedResult(context)
                // If AI accidentally sent a targetText label alongside TAP_XY, match the real control first
                if (decision.targetText.isNotBlank()) {
                    val textTap = service.tryTapExactOrPartialFast(decision.targetText)
                    if (textTap != null) return textTap
                }
                service.tapNormalized(decision.x, decision.y)
            }
            AgentActionType.DOUBLE_TAP -> {
                if (service == null) return notConnectedResult(context)
                service.doubleTapNormalized(decision.x, decision.y)
            }
            AgentActionType.LONG_PRESS -> {
                if (service == null) return notConnectedResult(context)
                service.longPressNormalized(decision.x, decision.y, decision.durationMs)
            }
            AgentActionType.DRAG -> {
                if (service == null) return notConnectedResult(context)
                service.dragNormalized(decision.x, decision.y, decision.endX, decision.endY, decision.durationMs)
            }
            AgentActionType.PINCH -> {
                if (service == null) return notConnectedResult(context)
                service.pinchNormalized(decision.x, decision.y, zoomIn = decision.direction.equals("UP", ignoreCase = true))
            }
            AgentActionType.TYPE_TEXT -> {
                if (service == null) return notConnectedResult(context)
                service.typeIntoEditable(decision.targetText)
            }
            AgentActionType.SCROLL, AgentActionType.SWIPE -> {
                if (service == null) return notConnectedResult(context)
                val hasCustomLine = (decision.endX != 0.5f || decision.endY != 0.5f) &&
                    (kotlin.math.abs(decision.endX - decision.x) > 0.08f || kotlin.math.abs(decision.endY - decision.y) > 0.08f)
                if (hasCustomLine) {
                    service.dragNormalized(
                        decision.x,
                        decision.y,
                        decision.endX,
                        decision.endY,
                        if (decision.durationMs > 0L) decision.durationMs else 180L,
                    )
                } else {
                    service.scrollInDirection(decision.direction)
                }
            }
            AgentActionType.PRESS_ENTER -> {
                if (service == null) return notConnectedResult(context)
                service.pressEnterOnFocused()
            }
            AgentActionType.WAIT -> ActionResult(true, "Waited briefly for screen to update.")
            AgentActionType.READ_SCREEN -> {
                if (service == null) return notConnectedResult(context)
                val snap = service.captureScreenSnapshot()
                val appName = snap.packageName.substringAfterLast('.').ifBlank { "screen" }
                val previewLabels = snap.elements
                    .map { it.label.trim() }
                    .filter { it.isNotEmpty() && it.length <= 36 }
                    .distinct()
                    .take(8)
                val detail = if (previewLabels.isEmpty()) {
                    "No readable controls found on $appName."
                } else {
                    "On $appName (${snap.elements.size} controls): ${previewLabels.joinToString(", ")}."
                }
                ActionResult(true, detail)
            }
            AgentActionType.DONE -> ActionResult(true, decision.spokenReply.ifBlank { "Completed." })
            AgentActionType.ASK_USER -> ActionResult(true, decision.spokenReply.ifBlank { "Waiting for your input." })
            AgentActionType.CANNOT_DO -> ActionResult(false, decision.spokenReply.ifBlank { "Cannot perform that action." })
        }
    }

    private fun notConnectedResult(context: Context): ActionResult {
        val enabled = isEnabledInSettings(context)
        return ActionResult(
            succeeded = false,
            detail = if (enabled) {
                "TapFlow Screen Control is ON in Settings, but Android hasn't bound it yet. Toggle it OFF and back ON in Accessibility Settings."
            } else {
                "TapFlow Screen Control (Accessibility Service) is not enabled yet. Enable it in Settings first."
            },
        )
    }

    private fun performGlobalOrFail(
        context: Context,
        service: TapFlowAccessibilityService?,
        globalAction: Int,
        label: String,
    ): ActionResult {
        if (service == null) return notConnectedResult(context)
        val ok = service.performGlobalAction(globalAction)
        return ActionResult(
            succeeded = ok,
            detail = if (ok) "Executed $label." else "System rejected $label action.",
        )
    }

    private data class CachedApp(val lowerLabel: String, val label: String, val packageName: String)

    @Volatile
    private var cachedApps: List<CachedApp> = emptyList()

    @Volatile
    private var cachedAppsAtMs: Long = 0L

    private fun getInstalledApps(context: Context): List<CachedApp> {
        val now = System.currentTimeMillis()
        val existing = cachedApps
        if (existing.isNotEmpty() && now - cachedAppsAtMs < 60_000L) return existing

        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val fresh = runCatching {
            pm.queryIntentActivities(launcherIntent, 0).map { info ->
                val label = info.loadLabel(pm).toString()
                CachedApp(label.lowercase(), label, info.activityInfo.packageName)
            }
        }.getOrDefault(emptyList())
        if (fresh.isNotEmpty()) {
            cachedApps = fresh
            cachedAppsAtMs = now
        }
        return fresh
    }

    fun canLaunchAppFast(context: Context, rawQuery: String): Boolean {
        val lowered = rawQuery.trim().lowercase()
        if (lowered.length < 2) return false
        return getInstalledApps(context).any {
            it.lowerLabel == lowered || (it.label.length >= 3 && it.lowerLabel.startsWith(lowered))
        }
    }

    fun openAppFast(context: Context, rawQuery: String): ActionResult? {
        val query = rawQuery.trim()
        if (query.length < 2) return null
        val lowered = query.lowercase()
        val apps = getInstalledApps(context)
        val matched = apps.firstOrNull {
            it.lowerLabel == lowered
        } ?: apps.firstOrNull {
            it.label.length >= 3 && it.lowerLabel.startsWith(lowered)
        } ?: return null

        val launchIntent = context.packageManager.getLaunchIntentForPackage(matched.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return null

        return try {
            context.startActivity(launchIntent)
            ActionResult(true, "Opened ${matched.label}.")
        } catch (e: Exception) {
            ActionResult(false, "Failed to open ${matched.label}: ${e.localizedMessage}")
        }
    }

    fun tryTapTextNow(query: String): ActionResult? {
        val service = serviceRef ?: return null
        return service.tryTapExactOrPartialFast(query)
    }

    private fun openAppByName(context: Context, rawQuery: String): ActionResult {
        val query = rawQuery.trim()
        if (query.isEmpty()) return ActionResult(false, "No app name specified.")

        val apps = getInstalledApps(context)
        val lowered = query.lowercase()

        val matched = apps.firstOrNull {
            it.lowerLabel == lowered
        } ?: apps.firstOrNull {
            it.lowerLabel.contains(lowered)
        } ?: apps.firstOrNull {
            it.packageName.lowercase().contains(lowered)
        }

        if (matched == null) {
            return ActionResult(false, "Could not find an installed app matching \"$query\".")
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(matched.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return ActionResult(false, "App \"${matched.label}\" cannot be launched.")

        return try {
            context.startActivity(launchIntent)
            ActionResult(true, "Opened ${matched.label}.")
        } catch (e: Exception) {
            ActionResult(false, "Failed to open ${matched.label}: ${e.localizedMessage}")
        }
    }
}

class TapFlowAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var liveVisionJob: Job? = null

    @Volatile
    private var lastPackage: String = ""

    @Volatile
    private var lastCaptureErrorCode: Int = 0

    internal fun hasScreenshotCapability(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val caps = runCatching { serviceInfo?.capabilities ?: 0 }.getOrDefault(0)
        return (caps and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0
    }

    internal fun updateLiveVisionLoop(enabled: Boolean) {
        val canVision = hasScreenshotCapability()
        val shouldRun = enabled && canVision
        TapFlowAgentStateHolder.update {
            it.copy(
                liveVisionAvailable = canVision,
                isLiveVisionActive = shouldRun,
            )
        }
        if (!shouldRun) {
            liveVisionJob?.cancel()
            liveVisionJob = null
            return
        }
        if (liveVisionJob?.isActive == true) return
        liveVisionJob = serviceScope.launch {
            // Brief settle after bind so Android never sees an aggressive capture call on startup
            delay(350L)
            while (isActive) {
                if (!TapFlowPrefs.isLiveVisionEnabled(this@TapFlowAccessibilityService) || !hasScreenshotCapability()) {
                    TapFlowAgentStateHolder.update { it.copy(isLiveVisionActive = false) }
                    break
                }
                val seqBefore = TapFlowAccessibilityBridge.currentEventSeq()
                val frame = takeScaledScreenshot(maxLongEdgePx = 720)
                if (frame != null) {
                    TapFlowAccessibilityBridge.storeLiveFrame(frame)
                    if (!frame.isRecycled) frame.recycle()
                    TapFlowAgentStateHolder.update {
                        if (it.isLiveVisionActive && it.liveVisionAvailable) it
                        else it.copy(isLiveVisionActive = true, liveVisionAvailable = true)
                    }
                    // Keep frame continuously warm (~950ms steady, or ~420ms right after screen changes)
                    TapFlowAccessibilityBridge.waitForScreenChange(
                        previousSeq = seqBefore,
                        minDelayMs = 420L,
                        maxWaitMs = 950L,
                        settleMs = 40L,
                    )
                } else {
                    val backoffMs = when (lastCaptureErrorCode) {
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> 500L
                        ERROR_TAKE_SCREENSHOT_INVALID_WINDOW, ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> 1500L
                        else -> 1200L
                    }
                    delay(backoffMs)
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Explicitly enforce critical flags at runtime in case OEM cached old service info.
        // Never start a foreground service from here — on Android 14+/HyperOS that can crash
        // the process and cause Settings to display "Not working. Tap for info."
        runCatching {
            val info = serviceInfo ?: AccessibilityServiceInfo()
            info.eventTypes = info.eventTypes or
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_FOCUSED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            info.flags = info.flags or
                AccessibilityServiceInfo.DEFAULT or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            info.notificationTimeout = 50L
            serviceInfo = info
        }.onFailure {
            Log.w(TAG, "Could not refresh AccessibilityServiceInfo flags", it)
        }

        TapFlowAccessibilityBridge.attach(this)
        updateLiveVisionLoop(TapFlowPrefs.isLiveVisionEnabled(this))
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        runCatching {
            // Defensive re-attach if the static bridge reference was ever cleared
            TapFlowAccessibilityBridge.attach(this)

            val pkg = event?.packageName?.toString()
            if (!pkg.isNullOrBlank()) {
                lastPackage = pkg
                TapFlowAgentStateHolder.update { it.copy(currentPackage = pkg) }
            }
            val type = event?.eventType
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
                type == AccessibilityEvent.TYPE_VIEW_CLICKED
            ) {
                TapFlowAccessibilityBridge.notifyScreenChanged()
            }
        }.onFailure {
            Log.w(TAG, "Ignored error in onAccessibilityEvent", it)
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        liveVisionJob?.cancel()
        liveVisionJob = null
        TapFlowAccessibilityBridge.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        liveVisionJob?.cancel()
        liveVisionJob = null
        serviceScope.cancel()
        TapFlowAccessibilityBridge.detach(this)
        super.onDestroy()
    }

    /**
     * Finds the actual visible application window root instead of blindly trusting
     * [rootInActiveWindow], which is often null or points at the floating orb overlay
     * when `flagRetrieveInteractiveWindows` is active.
     */
    private fun activeAppRootNode(): AccessibilityNodeInfo? {
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        if (windowList.isNotEmpty()) {
            val appWindows = windowList
                .filter { win ->
                    if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@filter false
                    val rect = Rect()
                    runCatching { win.getBoundsInScreen(rect) }
                    rect.height() >= 150 && win.root != null
                }
                .sortedByDescending { it.layer }

            // Prefer active/focused external app window so our own floating orb never hijacks reads
            val bestExternal = appWindows.firstOrNull { win ->
                val root = win.root
                root != null && root.packageName?.toString() != packageName && (win.isActive || win.isFocused)
            } ?: appWindows.firstOrNull { win ->
                win.root?.packageName?.toString() != packageName
            }

            bestExternal?.root?.let { return it }

            val ownApp = appWindows.firstOrNull { it.isActive || it.isFocused }
                ?: appWindows.firstOrNull()
            ownApp?.root?.let { return it }
        }
        return runCatching { rootInActiveWindow }.getOrNull()
    }

    fun currentForegroundPackage(): String =
        activeAppRootNode()?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: lastPackage

    private fun screenDimensions(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val dm = DisplayMetrics()
            val displayManager = getSystemService(DisplayManager::class.java)
            @Suppress("DEPRECATION")
            displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealMetrics(dm)
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    fun captureScreenSnapshot(): ScreenSnapshot {
        val (width, height) = screenDimensions()
        val root = activeAppRootNode() ?: return ScreenSnapshot(lastPackage, width, height, emptyList())
        val pkg = root.packageName?.toString().orEmpty().ifBlank { lastPackage }

        // Collect candidates across the ENTIRE screen (top, middle, AND bottom bars/FABs)
        // before sorting top-to-bottom and keeping the most actionable controls.
        data class Candidate(
            val priority: Int,
            val info: ScreenElementInfo,
        )

        val candidates = mutableListOf<Candidate>()
        val seenKeys = HashSet<String>()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 26 || candidates.size >= 160) return
            runCatching {
                val visible = node.isVisibleToUser
                val clickable = node.isClickable || node.isLongClickable
                val editable = node.isEditable
                val scrollable = node.isScrollable
                val directLabel = buildNodeLabel(node, includeViewId = false)
                val fullLabel = if (directLabel.isNotEmpty()) {
                    directLabel
                } else if (clickable || editable) {
                    buildChildTextSummary(node).ifEmpty { cleanedViewId(node) }
                } else {
                    ""
                }

                if (visible && (fullLabel.isNotEmpty() || clickable || editable || scrollable)) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    val coversWholeScreen = rect.width() >= width * 0.96f && rect.height() >= height * 0.90f
                    if (!rect.isEmpty && rect.width() >= 12 && rect.height() >= 12 && !(coversWholeScreen && !editable)) {
                        val cx = (rect.centerX().toFloat() / width).coerceIn(0.01f, 0.99f)
                        val cy = (rect.centerY().toFloat() / height).coerceIn(0.01f, 0.99f)
                        val shortClass = node.className?.toString()?.substringAfterLast('.').orEmpty()
                        val displayLabel = fullLabel.ifEmpty {
                            when {
                                editable -> "input field"
                                scrollable -> "scrollable area"
                                else -> "icon button"
                            }
                        }.take(48)

                        // De-duplicate overlapping identical label at nearly the same coordinate
                        val dedupeKey = "${displayLabel.lowercase()}|${(cx * 20).toInt()}|${(cy * 20).toInt()}"
                        if (seenKeys.add(dedupeKey)) {
                            val priority = when {
                                editable -> 0
                                clickable && fullLabel.isNotEmpty() -> 1
                                clickable -> 2
                                fullLabel.isNotEmpty() -> 3
                                scrollable -> 4
                                else -> 5
                            }
                            candidates.add(
                                Candidate(
                                    priority = priority,
                                    info = ScreenElementInfo(
                                        index = 0,
                                        label = displayLabel,
                                        className = shortClass,
                                        clickable = clickable,
                                        editable = editable,
                                        scrollable = scrollable,
                                        centerXNorm = cx,
                                        centerYNorm = cy,
                                    ),
                                )
                            )
                        }
                    }
                }
                val childCount = node.childCount
                for (i in 0 until childCount) {
                    val child = node.getChild(i) ?: continue
                    walk(child, depth + 1)
                }
            }
        }

        walk(root, 0)

        // Keep highest-priority interactive/labeled controls, then present top-to-bottom left-to-right
        val selected = candidates
            .sortedWith(compareBy<Candidate> { it.priority }.thenBy { it.info.centerYNorm })
            .take(65)
            .map { it.info }
            .sortedWith(compareBy<ScreenElementInfo> { (it.centerYNorm * 25).toInt() }.thenBy { it.centerXNorm })
            .mapIndexed { idx, item -> item.copy(index = idx) }

        return ScreenSnapshot(pkg, width, height, selected)
    }

    private fun cleanedViewId(node: AccessibilityNodeInfo): String {
        val raw = node.viewIdResourceName?.substringAfter(":id/")?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 36) return ""
        return raw.replace(Regex("[_\\-]+"), " ").trim()
    }

    private fun buildChildTextSummary(node: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        fun scan(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 3 || parts.size >= 2) return
            val t = buildNodeLabel(n, includeViewId = false)
            if (t.isNotEmpty() && t.length <= 30 && t !in parts) parts.add(t)
            for (i in 0 until n.childCount) {
                scan(n.getChild(i), d + 1)
                if (parts.size >= 2) return
            }
        }
        for (i in 0 until node.childCount) {
            scan(node.getChild(i), 0)
            if (parts.size >= 2) break
        }
        return parts.joinToString(" ").take(44)
    }

    private fun buildNodeLabel(node: AccessibilityNodeInfo, includeViewId: Boolean = true): String {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotEmpty()) return desc
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hint = node.hintText?.toString()?.trim().orEmpty()
            if (hint.isNotEmpty()) return hint
        }
        if (includeViewId) {
            val vid = cleanedViewId(node)
            if (vid.isNotEmpty()) return vid
        }
        return ""
    }

    private fun findNodesMatching(query: String): List<AccessibilityNodeInfo> {
        val root = activeAppRootNode() ?: return emptyList()
        val lowered = query.trim().lowercase()
        val exact = mutableListOf<AccessibilityNodeInfo>()
        val startsWith = mutableListOf<AccessibilityNodeInfo>()
        val partial = mutableListOf<AccessibilityNodeInfo>()
        val viewIdMatches = mutableListOf<AccessibilityNodeInfo>()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 26 || exact.isNotEmpty()) return
            runCatching {
                if (node.isVisibleToUser) {
                    val label = buildNodeLabel(node, includeViewId = false).lowercase()
                    val vid = cleanedViewId(node).lowercase()
                    when {
                        label.isNotEmpty() && label == lowered -> {
                            exact.add(node)
                            return
                        }
                        lowered.length >= 2 && label.isNotEmpty() && label.startsWith(lowered) -> startsWith.add(node)
                        lowered.length >= 2 && label.isNotEmpty() && label.contains(lowered) -> partial.add(node)
                        lowered.length >= 2 && vid.isNotEmpty() && (vid == lowered || vid.contains(lowered)) -> viewIdMatches.add(node)
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    walk(child, depth + 1)
                    if (exact.isNotEmpty()) return
                }
            }
        }

        walk(root, 0)
        return exact + startsWith + partial + viewIdMatches
    }

    internal fun tryTapExactOrPartialFast(query: String): ActionResult? {
        if (query.isBlank()) return null
        val matches = findNodesMatching(query)
        if (matches.isEmpty()) return null
        for (node in matches) {
            var current: AccessibilityNodeInfo? = node
            var hops = 0
            while (current != null && hops < 5) {
                if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return ActionResult(true, "Tapped \"$query\".")
                }
                current = current.parent
                hops++
            }
        }
        return null
    }

    suspend fun tapNodeByQuery(query: String): ActionResult {
        if (query.isBlank()) return ActionResult(false, "No control label provided to tap.")
        val matches = findNodesMatching(query)
        if (matches.isEmpty()) {
            return ActionResult(false, "Could not find \"$query\" on the current screen.")
        }

        // First try direct ACTION_CLICK walking up to clickable ancestors across matches
        for (node in matches) {
            var current: AccessibilityNodeInfo? = node
            var hops = 0
            while (current != null && hops < 5) {
                if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return ActionResult(true, "Tapped \"$query\".")
                }
                current = current.parent
                hops++
            }
        }

        // Fall back to real gesture tap at the first matching node with valid screen bounds
        for (node in matches) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (!rect.isEmpty && rect.width() > 0 && rect.height() > 0) {
                return tapPixel(rect.centerX().toFloat(), rect.centerY().toFloat(), "Tapped \"$query\".")
            }
        }
        return ActionResult(false, "Found \"$query\" but could not read its screen bounds.")
    }

    suspend fun takeScaledScreenshot(maxLongEdgePx: Int = 720): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return withTimeoutOrNull(1800L) {
            suspendCancellableCoroutine { cont ->
                val dispatched = runCatching {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val scaled = runCatching {
                                    val hwBuffer = screenshot.hardwareBuffer
                                    val rawHw = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    val sw = rawHw?.copy(Bitmap.Config.ARGB_8888, false)
                                    rawHw?.recycle()
                                    hwBuffer.close()
                                    if (sw == null) return@runCatching null
                                    val longEdge = max(sw.width, sw.height)
                                    if (longEdge <= maxLongEdgePx) {
                                        sw
                                    } else {
                                        val ratio = maxLongEdgePx.toFloat() / longEdge.toFloat()
                                        val targetW = (sw.width * ratio).roundToInt().coerceAtLeast(1)
                                        val targetH = (sw.height * ratio).roundToInt().coerceAtLeast(1)
                                        val out = Bitmap.createScaledBitmap(sw, targetW, targetH, true)
                                        if (out !== sw) sw.recycle()
                                        out
                                    }
                                }.onFailure {
                                    Log.w(TAG, "Screenshot conversion failed", it)
                                }.getOrNull()
                                if (scaled != null) lastCaptureErrorCode = 0
                                if (cont.isActive) cont.resume(scaled)
                            }

                            override fun onFailure(errorCode: Int) {
                                lastCaptureErrorCode = errorCode
                                Log.w(TAG, "takeScreenshot failed with errorCode=$errorCode")
                                if (cont.isActive) cont.resume(null)
                            }
                        },
                    )
                }.isSuccess
                if (!dispatched && cont.isActive) {
                    cont.resume(null)
                }
            }
        }
    }

    suspend fun tapNormalized(xNorm: Float, yNorm: Float): ActionResult {
        val (width, height) = screenDimensions()
        val x = (xNorm.coerceIn(0.01f, 0.99f) * width)
        val y = (yNorm.coerceIn(0.01f, 0.99f) * height)
        return tapPixel(x, y, "Tapped (${"%.2f".format(xNorm)}, ${"%.2f".format(yNorm)}).")
    }

    suspend fun doubleTapNormalized(xNorm: Float, yNorm: Float): ActionResult {
        val (width, height) = screenDimensions()
        val x = (xNorm.coerceIn(0.01f, 0.99f) * width)
        val y = (yNorm.coerceIn(0.01f, 0.99f) * height)
        TapFlowAgentStateHolder.emitTapIndicator(x, y)
        val path = Path().apply { moveTo(x, y) }
        val stroke1 = GestureDescription.StrokeDescription(path, 0L, 45L)
        val stroke2 = GestureDescription.StrokeDescription(path, 110L, 45L)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke1)
            .addStroke(stroke2)
            .build()
        val ok = dispatchGestureAwait(gesture)
        return ActionResult(ok, if (ok) "Double-tapped (${"%.2f".format(xNorm)}, ${"%.2f".format(yNorm)})." else "Double-tap failed.")
    }

    suspend fun longPressNormalized(xNorm: Float, yNorm: Float, durationMs: Long): ActionResult {
        val (width, height) = screenDimensions()
        val x = (xNorm.coerceIn(0.01f, 0.99f) * width)
        val y = (yNorm.coerceIn(0.01f, 0.99f) * height)
        TapFlowAgentStateHolder.emitTapIndicator(x, y)
        val holdMs = (if (durationMs > 0L) durationMs else 700L).coerceIn(400L, 2500L)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, holdMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAwait(gesture)
        return ActionResult(ok, if (ok) "Long-pressed (${"%.2f".format(xNorm)}, ${"%.2f".format(yNorm)}) for ${holdMs}ms." else "Long-press failed.")
    }

    suspend fun dragNormalized(
        startXNorm: Float,
        startYNorm: Float,
        endXNorm: Float,
        endYNorm: Float,
        durationMs: Long,
    ): ActionResult {
        val (width, height) = screenDimensions()
        val sx = startXNorm.coerceIn(0.01f, 0.99f) * width
        val sy = startYNorm.coerceIn(0.01f, 0.99f) * height
        val ex = endXNorm.coerceIn(0.01f, 0.99f) * width
        val ey = endYNorm.coerceIn(0.01f, 0.99f) * height
        TapFlowAgentStateHolder.emitTapIndicator(sx, sy)
        val dur = (if (durationMs > 0L) durationMs else 420L).coerceIn(120L, 2000L)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, dur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAwait(gesture)
        val label = "Dragged (${"%.2f".format(startXNorm)},${"%.2f".format(startYNorm)}) → (${"%.2f".format(endXNorm)},${"%.2f".format(endYNorm)})."
        return ActionResult(ok, if (ok) label else "Drag gesture failed.")
    }

    suspend fun pinchNormalized(xNorm: Float, yNorm: Float, zoomIn: Boolean): ActionResult {
        val (width, height) = screenDimensions()
        val cx = xNorm.coerceIn(0.15f, 0.85f) * width
        val cy = yNorm.coerceIn(0.15f, 0.85f) * height
        val spanNear = minOf(width, height) * 0.08f
        val spanFar = minOf(width, height) * 0.30f
        val (s1, e1, s2, e2) = if (zoomIn) {
            listOf(cx - spanNear, cx - spanFar, cx + spanNear, cx + spanFar)
        } else {
            listOf(cx - spanFar, cx - spanNear, cx + spanFar, cx + spanNear)
        }
        val path1 = Path().apply { moveTo(s1, cy); lineTo(e1, cy) }
        val path2 = Path().apply { moveTo(s2, cy); lineTo(e2, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path1, 0L, 300L))
            .addStroke(GestureDescription.StrokeDescription(path2, 0L, 300L))
            .build()
        val ok = dispatchGestureAwait(gesture)
        val label = if (zoomIn) "Zoomed in." else "Zoomed out."
        return ActionResult(ok, if (ok) label else "Pinch gesture failed.")
    }

    private suspend fun tapPixel(x: Float, y: Float, successLabel: String): ActionResult {
        TapFlowAgentStateHolder.emitTapIndicator(x, y)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAwait(gesture)
        return ActionResult(ok, if (ok) successLabel else "Gesture tap was cancelled.")
    }

    suspend fun scrollInDirection(direction: String): ActionResult {
        val (width, height) = screenDimensions()
        val cx = width * 0.5f
        val cy = height * 0.5f
        val (sx, sy, ex, ey) = when (direction.uppercase()) {
            "UP" -> listOf(cx, height * 0.30f, cx, height * 0.78f)
            "LEFT" -> listOf(width * 0.22f, cy, width * 0.80f, cy)
            "RIGHT" -> listOf(width * 0.80f, cy, width * 0.22f, cy)
            else -> listOf(cx, height * 0.78f, cx, height * 0.28f)
        }
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 110L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAwait(gesture)
        return ActionResult(ok, if (ok) "Scrolled ${direction.lowercase()}." else "Scroll gesture failed.")
    }

    fun typeIntoEditable(text: String): ActionResult {
        val root = activeAppRootNode() ?: return ActionResult(false, "No active window to type into.")
        val target = findFocusedOrFirstEditable(root)
            ?: return ActionResult(false, "No editable text field found on screen.")

        // Click + focus first so Compose/WebView inputs activate properly before SET_TEXT
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return ActionResult(
            succeeded = ok,
            detail = if (ok) "Typed \"$text\"." else "Could not enter text into field.",
        )
    }

    private fun findFocusedOrFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused

        var firstEditable: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || firstEditable != null) return
            if (node.isVisibleToUser && node.isEditable) {
                firstEditable = node
                return
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, depth + 1)
            }
        }
        walk(root, 0)
        return firstEditable
    }

    fun pressEnterOnFocused(): ActionResult {
        val root = activeAppRootNode() ?: return ActionResult(false, "No active window.")
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFocusedOrFirstEditable(root)
            ?: return ActionResult(false, "No active input field to submit.")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ok = focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            ActionResult(ok, if (ok) "Pressed Enter." else "Could not submit input.")
        } else {
            ActionResult(false, "Press Enter requires Android 11+; try tapping the search/send button instead.")
        }
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val dispatched = runCatching {
                dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null,
                )
            }.getOrDefault(false)
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
}
