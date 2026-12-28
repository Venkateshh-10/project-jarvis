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
 * Hardware-accelerated native Skydive-style floating orb <-> minimal pill View.
 * Design references: OpenSky (compact dark voice bar + live waveform, MIT) and
 * Freefall (collapsible capsule + unobtrusive edge docking, MIT).
 *
 * Zero dashboard, zero menus, zero extra buttons, zero keyboard, zero Compose overhead.
 * Stops its animation loop completely when COLLAPSED for ~0% idle battery/CPU usage.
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
    private var cachedBgHeight = -1f
    private var cachedBgExpanded = false
    private var cachedBgShader: LinearGradient? = null

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, v, context.resources.displayMetrics
    )

    private val rect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE6EDF8.toInt()
        textSize = sp(13f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val orbSizePx = dp(48f).toInt()
    private val pillHeightPx = dp(52f).toInt()
    private val pillWidthPx = min(
        dp(286f).toInt(),
        (context.resources.displayMetrics.widthPixels * 0.84f).toInt()
    )

    fun targetWidthPx(): Int = if (phase == OverlayPhase.COLLAPSED) orbSizePx else pillWidthPx
    fun targetHeightPx(): Int = if (phase == OverlayPhase.COLLAPSED) orbSizePx else pillHeightPx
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

    private fun accentColor(): Int = when (phase) {
        OverlayPhase.COLLAPSED -> 0xFF00E5FF.toInt()
        OverlayPhase.LISTENING -> 0xFF00E5FF.toInt()
        OverlayPhase.THINKING -> 0xFFF59E0B.toInt()
        OverlayPhase.ACTING -> 0xFF38BDF8.toInt()
        OverlayPhase.SPEAKING -> 0xFF10B981.toInt()
        OverlayPhase.STOPPED -> 0xFFEF4444.toInt()
        OverlayPhase.NEEDS_PERMISSION -> 0xFFF59E0B.toInt()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(2.5f)
        rect.set(pad, pad, w - pad, h - pad)
        val radius = rect.height() / 2f
        val accent = accentColor()

        // Advance continuous subtle phase ONLY when expanded (zero idle battery drain when collapsed).
        if (animating && phase != OverlayPhase.COLLAPSED) {
            val now = System.nanoTime()
            val dt = ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrameNs = now
            val speed = when (phase) {
                OverlayPhase.LISTENING -> 6.8f
                OverlayPhase.THINKING -> 5.0f
                OverlayPhase.ACTING -> 7.6f
                OverlayPhase.SPEAKING -> 8.2f
                else -> 3.0f
            }
            animPhaseRad = (animPhaseRad + dt * speed) % 628.318f
        }

        // Translucent dark obsidian glass capsule (cached shader = zero allocations per frame).
        val expandedLook = expandFraction >= 0.1f
        if (cachedBgShader == null || cachedBgHeight != rect.height() || cachedBgExpanded != expandedLook) {
            cachedBgHeight = rect.height()
            cachedBgExpanded = expandedLook
            cachedBgShader = LinearGradient(
                0f, rect.top, 0f, rect.bottom,
                if (expandedLook) 0xF4111B2E.toInt() else 0xE8101929.toInt(),
                if (expandedLook) 0xF0070B12.toInt() else 0xE0070B12.toInt(),
                Shader.TileMode.CLAMP
            )
        }
        bgPaint.shader = cachedBgShader
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        // Soft outer glow halo when active.
        if (expandFraction > 0.05f) {
            glowPaint.color = (accent and 0x00FFFFFF) or 0x33000000
            glowPaint.strokeWidth = dp(4f)
            canvas.drawRoundRect(rect, radius, radius, glowPaint)
        }

        // Crisp accent rim.
        borderPaint.color = if (expandFraction < 0.1f) {
            (accent and 0x00FFFFFF) or 0xB8000000.toInt()
        } else {
            (accent and 0x00FFFFFF) or 0xCC000000.toInt()
        }
        borderPaint.strokeWidth = dp(if (expandFraction < 0.1f) 1.5f else 1.3f)
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        if (expandFraction < 0.35f) {
            drawCollapsedOrbGlyph(canvas, w / 2f, h / 2f, accent)
        } else {
            drawExpandedPillContent(canvas, rect, accent)
        }

        if (animating && phase != OverlayPhase.COLLAPSED) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawCollapsedOrbGlyph(canvas: Canvas, cx: Float, cy: Float, accent: Int) {
        // Minimal concentric spark icon representing JARVIS (clean, calm, unobtrusive).
        glyphPaint.color = accent
        glyphPaint.strokeWidth = dp(1.8f)
        val r = dp(10.5f)
        canvas.drawCircle(cx, cy, r, glyphPaint)

        // Subtle inner wave dots (3 calm bars hinting voice readiness).
        barPaint.color = 0xFFE6EDF8.toInt()
        val bw = dp(2.2f)
        val gap = dp(4.2f)
        val heights = floatArrayOf(dp(5f), dp(10f), dp(5f))
        for (i in 0..2) {
            val bx = cx + (i - 1) * gap
            val bh = heights[i]
            canvas.drawRoundRect(bx - bw / 2f, cy - bh / 2f, bx + bw / 2f, cy + bh / 2f, bw / 2f, bw / 2f, barPaint)
        }
    }

    private fun drawExpandedPillContent(canvas: Canvas, bounds: RectF, accent: Int) {
        val alpha = ((expandFraction - 0.35f) / 0.65f).coerceIn(0f, 1f)
        val alphaByte = (alpha * 255).toInt()
        val cy = bounds.centerY()

        // Left: animated live state dot + subtle mic privacy ring when microphone is open.
        val dotX = bounds.left + dp(20f)
        val pulse = 0.5f + 0.5f * sin(animPhaseRad)
        if (micOpen || phase == OverlayPhase.SPEAKING || phase == OverlayPhase.ACTING) {
            dotPaint.color = (accent and 0x00FFFFFF) or (((0.20f + 0.25f * pulse) * alphaByte).toInt() shl 24)
            canvas.drawCircle(dotX, cy, dp(8.5f + 2.5f * pulse), dotPaint)
        }
        dotPaint.color = (accent and 0x00FFFFFF) or (alphaByte shl 24)
        canvas.drawCircle(dotX, cy, dp(4.5f), dotPaint)

        // Next: sleek compact animated waveform (12 rounded bars driven by real RMS).
        val waveStartX = dotX + dp(16f)
        val barCount = 12
        val barW = dp(2.3f)
        val barGap = dp(4.4f)
        val waveWidth = (barCount - 1) * barGap + barW
        val maxBarH = dp(20f)
        val minBarH = dp(3.5f)
        barPaint.color = (accent and 0x00FFFFFF) or ((0.92f * alphaByte).toInt() shl 24)
        for (i in 0 until barCount) {
            val envelope = 1f - abs((i - (barCount - 1) / 2f) / ((barCount - 1) / 2f)) * 0.45f
            val waveVal = when (phase) {
                OverlayPhase.LISTENING -> {
                    val live = (0.18f + 0.82f * rmsLevel)
                    (0.22f + 0.78f * abs(sin(animPhaseRad + i * 0.55f)) * live) * envelope
                }
                OverlayPhase.SPEAKING -> (0.30f + 0.70f * abs(sin(animPhaseRad * 1.1f + i * 0.65f))) * envelope
                OverlayPhase.ACTING, OverlayPhase.THINKING -> (0.20f + 0.45f * abs(sin(animPhaseRad * 0.8f + i * 0.5f))) * envelope
                OverlayPhase.STOPPED -> 0.14f
                else -> 0.18f
            }
            val bh = minBarH + (maxBarH - minBarH) * waveVal.coerceIn(0f, 1f)
            val bx = waveStartX + i * barGap
            canvas.drawRoundRect(bx, cy - bh / 2f, bx + barW, cy + bh / 2f, barW / 2f, barW / 2f, barPaint)
        }

        // Right-middle: single crisp concise status/transcript line.
        val textStartX = waveStartX + waveWidth + dp(12f)
        val stopHintReserve = dp(24f)
        val availTextW = (bounds.right - stopHintReserve - textStartX).coerceAtLeast(dp(40f))
        labelPaint.alpha = alphaByte
        val ellipsized = TextUtils.ellipsize(statusLine, labelPaint, availTextW, TextUtils.TruncateAt.END)
        val fm = labelPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(ellipsized, 0, ellipsized.length, textStartX, baseline, labelPaint)

        // Far right: ultra-subtle stop square indicator (whole pill is the stop tap target).
        val sx = bounds.right - dp(15f)
        val sHalf = dp(4f)
        barPaint.color = (if (phase == OverlayPhase.STOPPED) 0xFFEF4444.toInt() else 0xFF94A3B8.toInt())
        barPaint.alpha = (alphaByte * 0.85f).toInt()
        canvas.drawRoundRect(sx - sHalf, cy - sHalf, sx + sHalf, cy + sHalf, dp(1.5f), dp(1.5f), barPaint)
    }
}
