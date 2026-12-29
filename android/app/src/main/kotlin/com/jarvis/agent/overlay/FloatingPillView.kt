package com.jarvis.agent.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Hardware-accelerated JARVIS LIVE black-and-silver floating orb & persistent pill.
 * Matches the mandatory design reference:
 *  - Collapsed orb: 52dp brushed-silver concentric ring orb with crisp white mic icon.
 *  - Expanded pill: compact obsidian glass pill docked cleanly at bottom, glowing green dot,
 *    concise activity/status text ("Listening...", "Done • Listening..."), fine silver waveform.
 *
 * Zero dashboard, zero menus, zero buttons, zero keyboard, zero per-frame allocations.
 * Animation loop stops completely when COLLAPSED (~0% idle battery/CPU usage).
 */
class FloatingPillView(context: Context) : View(context) {

    var phase: OverlayPhase = OverlayPhase.COLLAPSED
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
            if (value == OverlayPhase.COLLAPSED) {
                animating = false
                invalidate()
            } else {
                startAnimLoop()
            }
        }

    var rmsLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (phase != OverlayPhase.COLLAPSED) invalidate()
        }

    var statusLine: String = "Listening..."
        set(value) {
            if (field == value) return
            field = value
            if (phase != OverlayPhase.COLLAPSED) invalidate()
        }

    var micOpen: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var expandFraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private var animating = false
    private var animPhaseRad = 0f
    private var lastFrameNs = 0L

    private var cachedH = -1f
    private var cachedExpanded = false
    private var cachedBgShader: LinearGradient? = null
    private var cachedRimShader: LinearGradient? = null

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, v, context.resources.displayMetrics
    )

    private val rect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val micPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFF3F5F8.toInt()
    }
    private val micFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFF3F5F8.toInt()
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF3F5F8.toInt()
        textSize = sp(13.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val orbSizePx = dp(52f).toInt()
    private val pillHeightPx = dp(48f).toInt()
    private val pillWidthPx = min(
        dp(282f).toInt(),
        (context.resources.displayMetrics.widthPixels * 0.80f).toInt()
    )

    fun orbSize(): Int = orbSizePx
    fun expandedWidth(): Int = pillWidthPx
    fun expandedHeight(): Int = pillHeightPx

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (orbSizePx + (pillWidthPx - orbSizePx) * expandFraction).toInt().coerceAtLeast(orbSizePx)
        val h = (orbSizePx + (pillHeightPx - orbSizePx) * expandFraction).toInt().coerceAtLeast(orbSizePx)
        setMeasuredDimension(w, h)
    }

    override fun onDetachedFromWindow() {
        animating = false
        super.onDetachedFromWindow()
    }

    private fun startAnimLoop() {
        if (animating) return
        animating = true
        lastFrameNs = System.nanoTime()
        postInvalidateOnAnimation()
    }

    private fun statusDotColor(): Int = when (phase) {
        OverlayPhase.LISTENING, OverlayPhase.SPEAKING -> 0xFF22C55E.toInt()
        OverlayPhase.ACTING -> 0xFFD0D6DE.toInt()
        OverlayPhase.THINKING, OverlayPhase.NEEDS_PERMISSION -> 0xFFF59E0B.toInt()
        OverlayPhase.STOPPED -> 0xFFEF4444.toInt()
        OverlayPhase.COLLAPSED -> 0xFF22C55E.toInt()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(2f)
        rect.set(pad, pad, w - pad, h - pad)
        val radius = rect.height() / 2f

        if (animating && phase != OverlayPhase.COLLAPSED) {
            val now = System.nanoTime()
            val dt = ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrameNs = now
            val speed = when (phase) {
                OverlayPhase.LISTENING -> 6.4f
                OverlayPhase.SPEAKING -> 8.2f
                OverlayPhase.ACTING -> 7.2f
                else -> 5.0f
            }
            animPhaseRad = (animPhaseRad + dt * speed) % 628.318f
        }

        val expandedLook = expandFraction >= 0.1f
        if (cachedBgShader == null || cachedH != rect.height() || cachedExpanded != expandedLook) {
            cachedH = rect.height()
            cachedExpanded = expandedLook
            cachedBgShader = LinearGradient(
                0f, rect.top, 0f, rect.bottom,
                if (expandedLook) 0xF5191B20.toInt() else 0xF01C1F25.toInt(),
                if (expandedLook) 0xF7090A0D.toInt() else 0xF208090B.toInt(),
                Shader.TileMode.CLAMP
            )
            cachedRimShader = LinearGradient(
                0f, rect.top, 0f, rect.bottom,
                0xFFE6EAF0.toInt(),
                0xFF555B65.toInt(),
                Shader.TileMode.CLAMP
            )
        }

        // Obsidian metallic glass capsule.
        bgPaint.shader = cachedBgShader
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        // Subtle brushed-silver specular outer bevel ring.
        rimPaint.shader = cachedRimShader
        rimPaint.strokeWidth = dp(if (expandedLook) 1.15f else 1.5f)
        canvas.drawRoundRect(rect, radius, radius, rimPaint)

        if (expandFraction < 0.35f) {
            drawCollapsedSilverOrb(canvas, w / 2f, h / 2f, radius)
        } else {
            drawExpandedPillContent(canvas, rect)
        }

        if (animating && phase != OverlayPhase.COLLAPSED) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawCollapsedSilverOrb(canvas: Canvas, cx: Float, cy: Float, outerR: Float) {
        // Subtle inner concentric silver ring matching reference 01 TAP ONCE.
        innerRimPaint.color = 0x44E6EAF0
        innerRimPaint.strokeWidth = dp(1f)
        canvas.drawCircle(cx, cy, outerR - dp(4.5f), innerRimPaint)

        // Crisp white minimal microphone vector glyph.
        val capW = dp(6.4f)
        val capH = dp(10.6f)
        val capRect = RectF(cx - capW / 2f, cy - dp(8.4f), cx + capW / 2f, cy - dp(8.4f) + capH)
        canvas.drawRoundRect(capRect, capW / 2f, capW / 2f, micFillPaint)

        micPaint.strokeWidth = dp(1.75f)
        val arcR = dp(6.2f)
        val arcRect = RectF(cx - arcR, cy - dp(4.6f), cx + arcR, cy + dp(5.2f))
        canvas.drawArc(arcRect, 0f, 180f, false, micPaint)
        canvas.drawLine(cx, cy + dp(5.2f), cx, cy + dp(9.0f), micPaint)
        canvas.drawLine(cx - dp(3.6f), cy + dp(9.0f), cx + dp(3.6f), cy + dp(9.0f), micPaint)
    }

    private fun drawExpandedPillContent(canvas: Canvas, bounds: RectF) {
        val alpha = ((expandFraction - 0.35f) / 0.65f).coerceIn(0f, 1f)
        val alphaByte = (alpha * 255).toInt()
        val cy = bounds.centerY()
        val dotColor = statusDotColor()

        // Left: glowing status dot (green = listening / ready across apps).
        val dotX = bounds.left + dp(19f)
        val pulse = 0.5f + 0.5f * sin(animPhaseRad)
        if (micOpen || phase == OverlayPhase.SPEAKING || phase == OverlayPhase.ACTING) {
            dotPaint.color = (dotColor and 0x00FFFFFF) or (((0.20f + 0.25f * pulse) * alphaByte).toInt() shl 24)
            canvas.drawCircle(dotX, cy, dp(7.6f + 2.0f * pulse), dotPaint)
        }
        dotPaint.color = (dotColor and 0x00FFFFFF) or (alphaByte shl 24)
        canvas.drawCircle(dotX, cy, dp(4.3f), dotPaint)

        // Right: crisp 18-bar fine silver/white vertical waveform matching Image 2.
        val barCount = 18
        val barW = dp(1.55f)
        val barGap = dp(3.4f)
        val waveTotalW = (barCount - 1) * barGap + barW
        val waveStartX = bounds.right - dp(16f) - waveTotalW
        val maxBarH = dp(20f)
        val minBarH = dp(2.4f)
        val waveBaseColor = if (phase == OverlayPhase.STOPPED) 0xFFEF4444.toInt() else 0xFFEAEFF5.toInt()
        wavePaint.color = (waveBaseColor and 0x00FFFFFF) or ((0.92f * alphaByte).toInt() shl 24)

        for (i in 0 until barCount) {
            val norm = (i - (barCount - 1) / 2f) / ((barCount - 1) / 2f)
            val env = (1f - norm * norm * 0.68f).coerceAtLeast(0.22f)
            val wVal = when (phase) {
                OverlayPhase.LISTENING -> {
                    val live = 0.26f + 0.74f * rmsLevel
                    (0.14f + 0.86f * abs(sin(animPhaseRad * 1.1f + i * 0.72f)) * live) * env
                }
                OverlayPhase.SPEAKING -> (0.28f + 0.72f * abs(sin(animPhaseRad * 1.25f + i * 0.85f))) * env
                OverlayPhase.ACTING, OverlayPhase.THINKING -> (0.18f + 0.42f * abs(sin(animPhaseRad * 0.85f + i * 0.6f))) * env
                OverlayPhase.STOPPED -> 0.12f
                else -> 0.18f
            }
            val bh = minBarH + (maxBarH - minBarH) * wVal.coerceIn(0f, 1f)
            val bx = waveStartX + i * barGap
            canvas.drawRoundRect(bx, cy - bh / 2f, bx + barW, cy + bh / 2f, barW / 2f, barW / 2f, wavePaint)
        }

        // Middle-left: crisp concise single-line label ("Listening...", "Done • Listening...").
        val textStartX = dotX + dp(14f)
        val availTextW = (waveStartX - dp(12f) - textStartX).coerceAtLeast(dp(40f))
        labelPaint.alpha = alphaByte
        val ellipsized = TextUtils.ellipsize(statusLine, labelPaint, availTextW, TextUtils.TruncateAt.END)
        val fm = labelPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(ellipsized, 0, ellipsized.length, textStartX, baseline, labelPaint)
    }
}
