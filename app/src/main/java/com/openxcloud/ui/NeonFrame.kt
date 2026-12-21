package com.openxcloud.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * The ring around the game under the thumb: a crisp line on the cover's edge with light falling
 * away from it, and nothing at all when the tile is not the selected one.
 *
 * The bloom is stacked strokes rather than a blur, so the hardware draws it while the grid is
 * already drawing the art; a wall of covers keeps its speed.
 */
class NeonFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var lit: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var accent: Int = 0xFFFFFFFF.toInt()
        set(value) {
            field = value
            invalidate()
        }

    var cornerRadiusDp: Float = 14f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        if (!lit) return
        val density = resources.displayMetrics.density
        val radius = cornerRadiusDp * density

        // Halo: three rings just outside the edge, each softer than the one before it.
        for (layer in 1..3) {
            val inset = -1f * layer * 1.8f * density
            box.set(inset, inset, width - inset, height - inset)
            paint.strokeWidth = (3.4f - layer * 0.6f) * density
            paint.color = withAlpha(accent, 54 / layer)
            canvas.drawRoundRect(box, radius + layer, radius + layer, paint)
        }

        // The ring itself: thin, bright and on the edge, which is what reads as "selected".
        box.set(0.9f * density, 0.9f * density, width - 0.9f * density, height - 0.9f * density)
        paint.strokeWidth = 1.8f * density
        paint.color = withAlpha(accent, 235)
        canvas.drawRoundRect(box, radius, radius, paint)
    }

    private fun withAlpha(value: Int, alpha: Int): Int =
        (value and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
