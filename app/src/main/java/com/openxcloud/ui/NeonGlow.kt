package com.openxcloud.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Two rings of light around whatever it is drawn behind: a tight one on the edge and a wider one
 * further out, both blurred so they read as glow rather than as lines.
 *
 * A blurred stroke is the one way to get a real halo on every device this app runs on — a
 * `RenderEffect` needs Android 12 and a blurred shadow needs a software canvas — so this view keeps
 * its own software layer. It is a thin strip behind a caption, not a full-screen surface.
 */
class NeonGlow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** How hard the rings burn, from 0 (invisible) to 1 (a game under the thumb). */
    var strength: Float = 0f
        set(value) {
            if (field == value) return
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var color: Int = 0xFF7BE33A.toInt()
        set(value) {
            field = value
            invalidate()
        }

    var cornerRadiusDp: Float = 10f
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        if (strength <= 0.01f) return
        val density = resources.displayMetrics.density
        val radius = cornerRadiusDp * density
        val width = width.toFloat()
        val height = height.toFloat()

        // The far ring: thin, wide and soft, so the glow reaches past the tag into the artwork.
        box.set(9f * density, 5f * density, width - 9f * density, height - 5f * density)
        paint.strokeWidth = 1.6f * density
        paint.style = Paint.Style.STROKE
        paint.color = alphaOf(color, (150 * strength).toInt())
        paint.setShadowLayer(16f * density, 0f, 0f, alphaOf(color, (200 * strength).toInt()))
        canvas.drawRoundRect(box, radius * 1.4f, radius * 1.4f, paint)

        // The near ring: brighter, tighter, and the one that actually draws the frame.
        box.set(4f * density, 2f * density, width - 4f * density, height - 2f * density)
        paint.strokeWidth = 2.2f * density
        paint.color = alphaOf(brighten(color, 0.55f), (245 * strength).toInt())
        paint.setShadowLayer(7f * density, 0f, 0f, alphaOf(brighten(color, 0.35f), 255))
        canvas.drawRoundRect(box, radius, radius, paint)

        // A wash of the same light inside the frame, so the tag looks lit rather than outlined.
        box.set(6f * density, 4f * density, width - 6f * density, height - 4f * density)
        paint.style = Paint.Style.FILL
        paint.color = alphaOf(color, (40 * strength).toInt())
        paint.setShadowLayer(12f * density, 0f, 0f, alphaOf(color, (60 * strength).toInt()))
        canvas.drawRoundRect(box, radius, radius, paint)
        paint.setShadowLayer(0f, 0f, 0f, 0)
    }

    private fun alphaOf(value: Int, alpha: Int): Int =
        (value and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun brighten(value: Int, amount: Float): Int {
        fun channel(shift: Int): Int {
            val base = (value shr shift) and 0xFF
            return (base + (255 - base) * amount).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
