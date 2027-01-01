package com.openxcloud.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Space UI double-ring selection glow around a game cover.
 *
 * The cover sits inset by [coverInsetDp] inside the tile wrapper so the dark air gap, the crisp
 * outer ring, and the soft outer bloom all draw cleanly inside this view's bounds without being
 * clipped. While focused, two opposite icy-white specular peaks orbit the outer ring and the outer
 * bloom breathes gently, drawn on the hardware canvas so grid scrolling stays smooth.
 */
class NeonFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var lit: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                startPulse()
            } else {
                stopPulse()
            }
            invalidate()
        }

    /** Distance from this view's outer edge to the cover art's rounded edge, in dp. */
    var coverInsetDp: Float = 8f

    /** Corner radius of the inner cover art, in dp. */
    var coverRadiusDp: Float = 12f

    /** Dark air gap separating the cover art from the outer glowing ring, in dp. */
    var gapDp: Float = 3.8f

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val box = RectF()
    private val shaderMatrix = Matrix()
    private var sweepShader: SweepGradient? = null
    private var lastW = 0
    private var lastH = 0
    private var lastOgui = false
    private var phase = 0f
    private var animator: ValueAnimator? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun startPulse() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulse() {
        animator?.cancel()
        animator = null
        phase = 0f
    }

    override fun onDetachedFromWindow() {
        stopPulse()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density
        val coverInset = coverInsetDp * density
        val coverRadius = coverRadiusDp * density

        if (!lit) {
            box.set(coverInset, coverInset, width - coverInset, height - coverInset)
            strokePaint.shader = null
            strokePaint.strokeWidth = 1f * density
            strokePaint.color = 0x2AB8CAE0
            canvas.drawRoundRect(box, coverRadius, coverRadius, strokePaint)
            return
        }

        val gap = gapDp * density
        val outerInset = (coverInset - gap).coerceAtLeast(3.0f * density)
        val outerRadius = coverRadius + (coverInset - outerInset)

        // Two smooth breathing swells per full specular orbit (0.74..1.0).
        val breath = 0.87f + 0.13f * sin(phase * 4.0 * PI).toFloat()

        val ogui = Skin.openGamepadUi
        val bloomColor = if (ogui) 0xFFBD93F9.toInt() else 0xFFCDE6FF.toInt()
        val innerColor = if (ogui) 0xFFFF79C6.toInt() else 0xFFD6E9F8.toInt()
        val ringColor = if (ogui) 0xFFBD93F9.toInt() else 0xFFC6D6E8.toInt()

        // 1. Soft outer halo bloom radiating outward from the outer ring.
        strokePaint.shader = null
        val bloomSteps = 5
        for (i in bloomSteps downTo 1) {
            val t = i.toFloat() / bloomSteps
            val spread = i * 0.72f * density
            val inset = (outerInset - spread).coerceAtLeast(0.6f * density)
            val rad = outerRadius + (outerInset - inset)
            box.set(inset, inset, width - inset, height - inset)
            strokePaint.strokeWidth = (2.2f + i * 1.35f) * density
            val alpha = ((1f - t) * (1f - t) * (if (ogui) 74f else 56f) * breath + 9f * breath).toInt()
            strokePaint.color = withAlpha(bloomColor, alpha)
            canvas.drawRoundRect(box, rad, rad, strokePaint)
        }

        // 2. Crisp inner rim hugging the cover art's rounded edge inside the dark gap.
        box.set(coverInset, coverInset, width - coverInset, height - coverInset)
        strokePaint.shader = null
        strokePaint.strokeWidth = if (ogui) 1.5f * density else 1.25f * density
        strokePaint.color = withAlpha(innerColor, (185 * breath).toInt())
        canvas.drawRoundRect(box, coverRadius, coverRadius, strokePaint)

        // 3. Outer glowing ring base sitting outside the dark gap.
        box.set(outerInset, outerInset, width - outerInset, height - outerInset)
        strokePaint.strokeWidth = 2.15f * density
        strokePaint.color = withAlpha(ringColor, (215 * breath).toInt())
        canvas.drawRoundRect(box, outerRadius, outerRadius, strokePaint)

        // 4. Dual-lobe orbiting liquid-light specular sweep on the outer ring (180° opposite peaks).
        val shader = ensureSweepShader(ogui)
        shaderMatrix.setRotate(phase * 360f, width / 2f, height / 2f)
        shader.setLocalMatrix(shaderMatrix)
        strokePaint.shader = shader
        strokePaint.strokeWidth = 2.45f * density
        strokePaint.color = 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(box, outerRadius, outerRadius, strokePaint)
        strokePaint.shader = null
    }

    private fun ensureSweepShader(ogui: Boolean): SweepGradient {
        val current = sweepShader
        if (current != null && lastW == width && lastH == height && lastOgui == ogui) return current
        lastW = width
        lastH = height
        lastOgui = ogui
        val colors = if (ogui) {
            intArrayOf(
                0x38BD93F9,
                0xE0FF79C6.toInt(),
                0xFFF8F8F2.toInt(),
                0xE0FF79C6.toInt(),
                0x38BD93F9,
                0xE0FF79C6.toInt(),
                0xFFF8F8F2.toInt(),
                0xE0FF79C6.toInt(),
                0x38BD93F9,
            )
        } else {
            intArrayOf(
                0x28A9C4DC,
                0xCCE8F4FF.toInt(),
                0xFFFFFFFF.toInt(),
                0xCCE8F4FF.toInt(),
                0x28A9C4DC,
                0xCCE8F4FF.toInt(),
                0xFFFFFFFF.toInt(),
                0xCCE8F4FF.toInt(),
                0x28A9C4DC,
            )
        }
        return SweepGradient(
            width / 2f,
            height / 2f,
            colors,
            floatArrayOf(
                0.00f,
                0.10f,
                0.18f,
                0.28f,
                0.50f,
                0.60f,
                0.68f,
                0.78f,
                1.00f,
            ),
        ).also { sweepShader = it }
    }

    private fun withAlpha(value: Int, alpha: Int): Int =
        (value and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
