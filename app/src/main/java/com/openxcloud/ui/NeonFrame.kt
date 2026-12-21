package com.openxcloud.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * The light around a game's cover: a ring that breathes outward and a band of light that travels
 * round it while the tile has the controller's focus.
 *
 * There is no blur here on purpose. A blurred ring needs Android 12's `RenderEffect` or a software
 * layer per tile, and a wall of covers is exactly where that shows up as dropped frames. The bloom
 * is four strokes stacked outward with falling alpha — the same look, drawn by the hardware on the
 * grid it is already drawing.
 */
class NeonFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Whether the tile is under the thumb or the controller: only then does the ring travel. */
    var lit: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) spin?.cancel()
            invalidate()
        }

    var accent: Int = 0xFF7BE33A.toInt()
        set(value) {
            field = value
            gradient = null
            invalidate()
        }

    var cornerRadiusDp: Float = 14f

    private var spin: ValueAnimator? = null
    private var angle = 0f
    private var gradient: SweepGradient? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Starts or stops the travelling band. Called from the tile's focus change. */
    fun spin(active: Boolean) {
        if (active) {
            if (spin?.isRunning == true) return
            spin = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 2600L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    angle = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            spin?.cancel()
            spin = null
            angle = 0f
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        spin?.cancel()
        spin = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val radius = cornerRadiusDp * density
        val glow = if (lit) 1f else 0.35f

        // The bloom: four rings from the edge outwards, each softer than the last.
        for (layer in 3 downTo 0) {
            val inset = (1.5f + layer * 1.6f) * density
            box.set(inset, inset, width - inset, height - inset)
            paint.shader = null
            paint.strokeWidth = (1.2f + layer * 0.5f) * density
            paint.color = withAlpha(accent, (26 + layer * 22) * glow.toInt().coerceAtLeast(1))
            canvas.drawRoundRect(box, radius, radius, paint)
        }

        // The frame itself, lit from the edge inwards so the cover keeps its own colour.
        box.set(1f * density, 1f * density, width - 1f * density, height - 1f * density)
        paint.strokeWidth = 2.4f * density
        paint.color = withAlpha(brighten(accent, if (lit) 0.35f else 0.1f), if (lit) 255 else 90)
        canvas.drawRoundRect(box, radius, radius, paint)

        if (!lit) return

        // A band of light running round the frame: the "advanced" part, and it costs one shader.
        val sweep = gradient ?: SweepGradient(
            width / 2f,
            height / 2f,
            intArrayOf(
                withAlpha(accent, 40),
                withAlpha(accent, 235),
                withAlpha(brighten(accent, 0.75f), 255),
                withAlpha(accent, 235),
                withAlpha(accent, 40),
            ),
            floatArrayOf(0f, 0.18f, 0.3f, 0.46f, 0.72f),
        ).also { gradient = it }
        paint.shader = sweep
        paint.strokeWidth = 3.2f * density
        paint.color = 0xFFFFFFFF.toInt()
        canvas.save()
        canvas.rotate(angle, width / 2f, height / 2f)
        canvas.drawRoundRect(box, radius, radius, paint)
        canvas.restore()
        paint.shader = null
    }

    private fun withAlpha(value: Int, alpha: Int): Int =
        (value and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun brighten(value: Int, amount: Float): Int {
        fun channel(shift: Int): Int {
            val base = (value shr shift) and 0xFF
            return (base + (255 - base) * amount).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
