package com.example.automation

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * Custom animated 3D glassmorphic AI orb rendered smoothly on Canvas for the floating controller.
 * Adapts its gradient palette, breathing halo, live indicator dot, and inner glyph to TapFlow's
 * current state (idle, watching live, wake-word armed, listening, thinking/acting, speaking, error).
 */
class TapFlowOrbView(context: Context) : View(context) {

    private var phase: AgentPhase = AgentPhase.IDLE
    private var liveVisionActive: Boolean = false
    private var wakeListening: Boolean = false
    private var pressedScale: Float = 1f
    private var animProgress: Float = 0f

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF0B141A")
        style = Paint.Style.FILL
    }
    private val badgeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sparkPath = Path()
    private val arcRect = RectF()

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener {
            animProgress = it.animatedFraction
            invalidate()
        }
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun updateState(
        newPhase: AgentPhase,
        isLiveVision: Boolean,
        isWakeListening: Boolean,
    ) {
        val changed = phase != newPhase || liveVisionActive != isLiveVision || wakeListening != isWakeListening
        phase = newPhase
        liveVisionActive = isLiveVision
        wakeListening = isWakeListening
        if (changed) {
            syncAnimation()
            invalidate()
        }
    }

    fun setPressedEffect(pressed: Boolean) {
        pressedScale = if (pressed) 0.90f else 1f
        animate()
            .scaleX(pressedScale)
            .scaleY(pressedScale)
            .setDuration(110L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    private fun syncAnimation() {
        val needsAnim = phase == AgentPhase.LISTENING ||
            phase == AgentPhase.THINKING ||
            phase == AgentPhase.ACTING ||
            phase == AgentPhase.SPEAKING ||
            wakeListening
        if (needsAnim && isAttachedToWindow) {
            if (!animator.isStarted) animator.start()
        } else {
            animator.cancel()
            animProgress = 0f
        }
    }

    private fun palette(): Triple<Int, Int, Int> = when (phase) {
        AgentPhase.LISTENING -> Triple(
            Color.parseColor("#FFFB923C"),
            Color.parseColor("#FFEA580C"),
            Color.parseColor("#FFFDE047"),
        )
        AgentPhase.THINKING, AgentPhase.ACTING -> Triple(
            Color.parseColor("#FF2DD4BF"),
            Color.parseColor("#FF0F766E"),
            Color.parseColor("#FF99F6E4"),
        )
        AgentPhase.SPEAKING -> Triple(
            Color.parseColor("#FF38BDF8"),
            Color.parseColor("#FF0369A1"),
            Color.parseColor("#FFBAE6FD"),
        )
        AgentPhase.ERROR -> Triple(
            Color.parseColor("#FFFB7185"),
            Color.parseColor("#FFBE123C"),
            Color.parseColor("#FFFECDD3"),
        )
        AgentPhase.IDLE -> if (wakeListening) {
            Triple(
                Color.parseColor("#FF14B8A6"),
                Color.parseColor("#FF0A5C61"),
                Color.parseColor("#FFFACC15"),
            )
        } else {
            Triple(
                Color.parseColor("#FF14B8A6"),
                Color.parseColor("#FF084C52"),
                Color.parseColor("#FF5EEAD4"),
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val maxR = minOf(w, h) / 2f
        val bodyR = maxR * 0.74f
        val (topColor, bottomColor, glowColor) = palette()

        // 1. Soft breathing ambient halo
        val wave = (sin(animProgress * Math.PI * 2.0) * 0.5 + 0.5).toFloat()
        val haloAlpha = when (phase) {
            AgentPhase.LISTENING -> 95 + (wave * 70).toInt()
            AgentPhase.THINKING, AgentPhase.ACTING, AgentPhase.SPEAKING -> 75 + (wave * 55).toInt()
            else -> if (wakeListening) 60 + (wave * 35).toInt() else 55
        }
        val haloR = bodyR * (1.18f + wave * 0.16f)
        haloPaint.shader = RadialGradient(
            cx, cy, haloR,
            intArrayOf(
                Color.argb(haloAlpha, Color.red(glowColor), Color.green(glowColor), Color.blue(glowColor)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, haloR, haloPaint)

        // 2. Main 3D gradient orb body
        bodyPaint.shader = LinearGradient(
            cx - bodyR * 0.7f,
            cy - bodyR,
            cx + bodyR * 0.7f,
            cy + bodyR,
            intArrayOf(topColor, bottomColor),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, bodyR, bodyPaint)

        // 3. Glossy upper glass reflection highlight
        glossPaint.shader = RadialGradient(
            cx - bodyR * 0.28f,
            cy - bodyR * 0.36f,
            bodyR * 0.75f,
            intArrayOf(Color.argb(115, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, bodyR, glossPaint)

        // 4. Crisp luminous rim stroke
        ringPaint.strokeWidth = maxOf(2f, maxR * 0.055f)
        ringPaint.color = Color.argb(
            if (phase == AgentPhase.IDLE && !wakeListening) 190 else 235,
            Color.red(glowColor),
            Color.green(glowColor),
            Color.blue(glowColor),
        )
        canvas.drawCircle(cx, cy, bodyR - ringPaint.strokeWidth * 0.5f, ringPaint)

        // 5. Dynamic center glyph
        when (phase) {
            AgentPhase.LISTENING -> drawSoundBars(canvas, cx, cy, bodyR, wave)
            AgentPhase.THINKING, AgentPhase.ACTING -> drawOrbitalSpinner(canvas, cx, cy, bodyR)
            AgentPhase.SPEAKING -> drawSoundBars(canvas, cx, cy, bodyR, wave)
            else -> drawAiSpark(canvas, cx, cy, bodyR * 0.52f)
        }

        // 6. Status badge dot (emerald = live vision watching, gold = Hey Flow armed)
        if (phase == AgentPhase.IDLE && (liveVisionActive || wakeListening)) {
            val dotColor = if (wakeListening) Color.parseColor("#FFFACC15") else Color.parseColor("#FF22C55E")
            val angle = -Math.PI / 4.0
            val dx = cx + (cos(angle) * bodyR * 0.80f).toFloat()
            val dy = cy + (sin(angle) * bodyR * 0.80f).toFloat()
            val badgeR = bodyR * 0.25f
            canvas.drawCircle(dx, dy, badgeR, badgeBgPaint)
            badgeDotPaint.color = dotColor
            canvas.drawCircle(dx, dy, badgeR * 0.68f, badgeDotPaint)
        }
    }

    private fun drawAiSpark(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val inner = r * 0.29f
        sparkPath.reset()
        sparkPath.moveTo(cx, cy - r)
        sparkPath.quadTo(cx + inner * 0.4f, cy - inner * 0.4f, cx + r, cy)
        sparkPath.quadTo(cx + inner * 0.4f, cy + inner * 0.4f, cx, cy + r)
        sparkPath.quadTo(cx - inner * 0.4f, cy + inner * 0.4f, cx - r, cy)
        sparkPath.quadTo(cx - inner * 0.4f, cy - inner * 0.4f, cx, cy - r)
        sparkPath.close()
        glyphPaint.alpha = 245
        canvas.drawPath(sparkPath, glyphPaint)

        // Subtle secondary sparkle dot at upper right
        val smallR = r * 0.16f
        canvas.drawCircle(cx + r * 0.55f, cy - r * 0.55f, smallR, glyphPaint)
    }

    private fun drawSoundBars(canvas: Canvas, cx: Float, cy: Float, bodyR: Float, wave: Float) {
        val barWidth = bodyR * 0.13f
        val gap = bodyR * 0.24f
        glyphPaint.strokeWidth = barWidth
        glyphPaint.alpha = 250
        val heights = floatArrayOf(
            bodyR * (0.28f + 0.34f * wave),
            bodyR * (0.62f - 0.18f * wave),
            bodyR * (0.34f + 0.38f * (1f - wave)),
        )
        for (i in -1..1) {
            val x = cx + i * gap
            val halfH = heights[i + 1] * 0.55f
            canvas.drawLine(x, cy - halfH, x, cy + halfH, glyphPaint)
        }
    }

    private fun drawOrbitalSpinner(canvas: Canvas, cx: Float, cy: Float, bodyR: Float) {
        val r = bodyR * 0.48f
        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        arcPaint.strokeWidth = maxOf(3f, bodyR * 0.13f)
        val startAngle = animProgress * 360f
        arcPaint.alpha = 245
        canvas.drawArc(arcRect, startAngle, 210f, false, arcPaint)
        arcPaint.alpha = 110
        canvas.drawArc(arcRect, startAngle + 235f, 80f, false, arcPaint)
    }
}

/**
 * Lightweight expanding touch-ring view shown briefly over the exact screen coordinate
 * whenever TapFlow taps, double-taps, long-presses, or drags.
 */
class TapRippleView(context: Context) : View(context) {
    private var progress: Float = 0f
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun play(onDone: () -> Unit) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedFraction
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onDone()
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = minOf(cx, cy) * 0.90f
        val alpha = ((1f - progress) * 230).toInt().coerceIn(0, 230)

        ringPaint.color = Color.argb(alpha, 94, 234, 212)
        ringPaint.strokeWidth = maxOf(3f, maxR * 0.12f * (1f - progress * 0.4f))
        canvas.drawCircle(cx, cy, maxR * (0.28f + 0.72f * progress), ringPaint)

        dotPaint.color = Color.argb(alpha, 20, 184, 166)
        canvas.drawCircle(cx, cy, maxR * 0.22f * (1f - progress * 0.5f), dotPaint)
    }
}
