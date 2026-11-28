package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import com.example.model.CursorMode
import com.example.model.HudCursorState

/**
 * Lightweight, zero-allocation Sci-Fi HUD Cursor View rendered inside TYPE_ACCESSIBILITY_OVERLAY.
 * Only draws the glowing translucent cursor ring — nothing else is ever placed on screen.
 */
class HudCursorView(context: Context) : View(context) {

    private var state: HudCursorState = HudCursorState()
    private var lastPulseSeq: Long = 0L
    private var pulseStartMs: Long = 0L

    private val density = resources.displayMetrics.density
    private val ringRadiusPx = 15f * density
    private val outerGlowRadiusPx = 28f * density
    private val holdArcRadiusPx = 21f * density

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val innerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }

    private val arcRect = RectF()
    private var cachedGlowX = Float.NaN
    private var cachedGlowY = Float.NaN
    private var cachedGlowColor = 0

    fun renderState(newState: HudCursorState) {
        if (newState.pulseSequence != lastPulseSeq) {
            lastPulseSeq = newState.pulseSequence
            pulseStartMs = SystemClock.uptimeMillis()
        }
        state = newState
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!state.isVisible || state.mode == CursorMode.HIDDEN) return

        val cx = state.screenX.coerceIn(0f, width.toFloat().coerceAtLeast(1f))
        val cy = state.screenY.coerceIn(0f, height.toFloat().coerceAtLeast(1f))

        val (baseColor, baseAlpha) = when (state.mode) {
            CursorMode.HOVER -> COLOR_CYAN to 235
            CursorMode.DRAG -> COLOR_GREEN to 245
            CursorMode.SCROLL -> COLOR_AMBER to 240
            CursorMode.VOICE -> COLOR_VIOLET to 245
            CursorMode.PAUSED -> COLOR_RED to 118
            CursorMode.HIDDEN -> return
        }

        // Soft translucent radial aura
        if (cachedGlowX != cx || cachedGlowY != cy || cachedGlowColor != baseColor) {
            val centerGlowAlpha = if (state.mode == CursorMode.PAUSED) 45 else 92
            val glowColor = Color.argb(
                centerGlowAlpha,
                Color.red(baseColor),
                Color.green(baseColor),
                Color.blue(baseColor),
            )
            glowPaint.shader = RadialGradient(
                cx,
                cy,
                outerGlowRadiusPx,
                intArrayOf(glowColor, Color.TRANSPARENT),
                floatArrayOf(0.2f, 1f),
                Shader.TileMode.CLAMP,
            )
            cachedGlowX = cx
            cachedGlowY = cy
            cachedGlowColor = baseColor
        }
        canvas.drawCircle(cx, cy, outerGlowRadiusPx, glowPaint)

        // Primary glowing ring
        ringPaint.color = baseColor
        ringPaint.alpha = baseAlpha
        val dynamicRadius = when (state.mode) {
            CursorMode.DRAG -> ringRadiusPx * 0.86f
            CursorMode.VOICE -> {
                val wave = ((SystemClock.uptimeMillis() % 900L) / 900f)
                ringRadiusPx * (1f + 0.14f * kotlin.math.sin(wave * Math.PI * 2.0).toFloat())
            }
            else -> ringRadiusPx
        }
        canvas.drawCircle(cx, cy, dynamicRadius, ringPaint)

        // Micro precision cross-ticks on the ring (minimal sci-fi HUD reticle)
        tickPaint.color = baseColor
        tickPaint.alpha = (baseAlpha * 0.72f).toInt()
        val innerTick = dynamicRadius + 2f * density
        val outerTick = dynamicRadius + 5.5f * density
        canvas.drawLine(cx - outerTick, cy, cx - innerTick, cy, tickPaint)
        canvas.drawLine(cx + innerTick, cy, cx + outerTick, cy, tickPaint)
        canvas.drawLine(cx, cy - outerTick, cx, cy - innerTick, tickPaint)
        canvas.drawLine(cx, cy + innerTick, cx, cy + outerTick, tickPaint)

        // Center pinpoint dot
        innerDotPaint.color = baseColor
        innerDotPaint.alpha = baseAlpha
        canvas.drawCircle(cx, cy, 2.4f * density, innerDotPaint)

        // Hold timer radial progress arc (OK 0.5s, Shaka 0.3s, Clutch 1.5s, Long Press 0.45s)
        if (state.holdProgress > 0.02f) {
            progressPaint.color = baseColor
            progressPaint.alpha = 245
            arcRect.set(
                cx - holdArcRadiusPx,
                cy - holdArcRadiusPx,
                cx + holdArcRadiusPx,
                cy + holdArcRadiusPx,
            )
            canvas.drawArc(arcRect, -90f, 360f * state.holdProgress.coerceIn(0f, 1f), false, progressPaint)
        }

        // Expanding confirmation ripple on tap / action commit
        if (pulseStartMs > 0L) {
            val elapsed = SystemClock.uptimeMillis() - pulseStartMs
            if (elapsed in 0L..PULSE_DURATION_MS) {
                val t = elapsed.toFloat() / PULSE_DURATION_MS.toFloat()
                val pulseRadius = dynamicRadius + (26f * density * t)
                pulsePaint.color = baseColor
                pulsePaint.alpha = ((1f - t) * 210f).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, pulseRadius, pulsePaint)
                postInvalidateOnAnimation()
            } else {
                pulseStartMs = 0L
            }
        }

        if (state.mode == CursorMode.VOICE) {
            postInvalidateOnAnimation()
        }
    }

    companion object {
        private const val COLOR_CYAN = 0xFF00E5FF.toInt()
        private const val COLOR_GREEN = 0xFF00E676.toInt()
        private const val COLOR_AMBER = 0xFFFFB300.toInt()
        private const val COLOR_VIOLET = 0xFFB388FF.toInt()
        private const val COLOR_RED = 0xFFFF5252.toInt()
        private const val PULSE_DURATION_MS = 280L
    }
}
