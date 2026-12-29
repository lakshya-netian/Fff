package com.example.core

import android.content.Context
import android.content.SharedPreferences

/**
 * Local persistent store for TapFlow settings so toggles, overlay state,
 * floating orb styling/position, voice tuning, and active tab survive app
 * backgrounding, kills, and cold restarts.
 */
object TapFlowPrefs {
    private const val PREFS_NAME = "tapflow_settings"

    private const val KEY_AUTO_SPEAK = "auto_speak"
    private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
    private const val KEY_OVERLAY_X = "overlay_x"
    private const val KEY_OVERLAY_Y = "overlay_y"
    private const val KEY_AUTO_CAPTURE_MEMORIES = "auto_capture_memories"
    private const val KEY_AUTO_LEARN_MISTAKES = "auto_learn_mistakes"
    private const val KEY_ACTIVE_TAB = "active_tab"
    private const val KEY_LIVE_VISION_ENABLED = "live_vision_enabled"
    private const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
    private const val KEY_WAKE_WORD_TESTED = "wake_word_tested"
    private const val KEY_SILENCE_CONFIRM_MS = "silence_confirm_ms"
    private const val KEY_SPEECH_RATE = "speech_rate"
    private const val KEY_WAKE_BEEP = "wake_beep"
    private const val KEY_HAPTICS = "haptics"
    private const val KEY_ORB_EDGE_SNAP = "orb_edge_snap"
    private const val KEY_ORB_SIZE_DP = "orb_size_dp"
    private const val KEY_AUTO_RECOVER = "auto_recover"
    private const val KEY_SHOW_TAP_INDICATOR = "show_tap_indicator"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoSpeak(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_SPEAK, true)

    fun setAutoSpeak(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_SPEAK, enabled).commit()
    }

    fun isOverlayEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OVERLAY_ENABLED, false)

    fun setOverlayEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_OVERLAY_ENABLED, enabled).commit()
    }

    fun getOverlayPosition(context: Context, defaultX: Int, defaultY: Int): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_OVERLAY_X, defaultX) to p.getInt(KEY_OVERLAY_Y, defaultY)
    }

    fun setOverlayPosition(context: Context, x: Int, y: Int) {
        prefs(context).edit()
            .putInt(KEY_OVERLAY_X, x)
            .putInt(KEY_OVERLAY_Y, y)
            .apply()
    }

    fun clearOverlayPosition(context: Context) {
        prefs(context).edit()
            .remove(KEY_OVERLAY_X)
            .remove(KEY_OVERLAY_Y)
            .commit()
    }

    fun isAutoCaptureMemories(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_CAPTURE_MEMORIES, true)

    fun setAutoCaptureMemories(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_CAPTURE_MEMORIES, enabled).commit()
    }

    fun isAutoLearnMistakes(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_LEARN_MISTAKES, true)

    fun setAutoLearnMistakes(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_LEARN_MISTAKES, enabled).commit()
    }

    fun getActiveTab(context: Context): String =
        prefs(context).getString(KEY_ACTIVE_TAB, "AGENT").orEmpty().ifBlank { "AGENT" }

    fun setActiveTab(context: Context, tabName: String) {
        prefs(context).edit().putString(KEY_ACTIVE_TAB, tabName).apply()
    }

    fun isLiveVisionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LIVE_VISION_ENABLED, true)

    fun setLiveVisionEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LIVE_VISION_ENABLED, enabled).commit()
    }

    fun isWakeWordEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WAKE_WORD_ENABLED, false)

    fun setWakeWordEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WAKE_WORD_ENABLED, enabled).commit()
    }

    fun isWakeWordTested(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WAKE_WORD_TESTED, false)

    fun setWakeWordTested(context: Context, tested: Boolean) {
        prefs(context).edit().putBoolean(KEY_WAKE_WORD_TESTED, tested).commit()
    }

    fun getSilenceConfirmMs(context: Context): Long =
        prefs(context).getLong(KEY_SILENCE_CONFIRM_MS, 2000L).coerceIn(1200L, 4000L)

    fun setSilenceConfirmMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(KEY_SILENCE_CONFIRM_MS, ms.coerceIn(1200L, 4000L)).commit()
    }

    fun getSpeechRate(context: Context): Float =
        prefs(context).getFloat(KEY_SPEECH_RATE, 1.06f).coerceIn(0.8f, 1.5f)

    fun setSpeechRate(context: Context, rate: Float) {
        prefs(context).edit().putFloat(KEY_SPEECH_RATE, rate.coerceIn(0.8f, 1.5f)).commit()
    }

    fun isWakeBeepEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WAKE_BEEP, true)

    fun setWakeBeepEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WAKE_BEEP, enabled).commit()
    }

    fun isHapticsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HAPTICS, true)

    fun setHapticsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HAPTICS, enabled).commit()
    }

    fun isOrbEdgeSnapEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ORB_EDGE_SNAP, true)

    fun setOrbEdgeSnapEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ORB_EDGE_SNAP, enabled).commit()
    }

    fun getOrbSizeDp(context: Context): Int =
        prefs(context).getInt(KEY_ORB_SIZE_DP, 58).coerceIn(46, 72)

    fun setOrbSizeDp(context: Context, sizeDp: Int) {
        prefs(context).edit().putInt(KEY_ORB_SIZE_DP, sizeDp.coerceIn(46, 72)).commit()
    }

    fun isAutoRecoverEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_RECOVER, true)

    fun setAutoRecoverEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_RECOVER, enabled).commit()
    }

    fun isShowTapIndicator(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_TAP_INDICATOR, true)

    fun setShowTapIndicator(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_TAP_INDICATOR, enabled).commit()
    }
}
