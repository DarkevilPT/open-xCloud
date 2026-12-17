package com.openxcloud.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.random.Random

/**
 * A calm night sky behind the library: a deep vertical gradient with a few hundred stars, some
 * brighter than others. Drawn once per size change, so it costs nothing while scrolling.
 */
class StarfieldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stars = mutableListOf<Star>()
    private var built = false

    private data class Star(val x: Float, val y: Float, val radius: Float, val alpha: Int)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        backgroundPaint.shader = LinearGradient(
            0f, 0f, w * 0.35f, h.toFloat(),
            intArrayOf(
                Color.parseColor("#070B14"),
                Color.parseColor("#0B1024"),
                Color.parseColor("#080A16"),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        buildStars(w, h)
    }

    private fun buildStars(w: Int, h: Int) {
        stars.clear()
        if (w <= 0 || h <= 0) return
        val random = Random(7)
        val count = (w * h / 4200).coerceIn(90, 900)
        repeat(count) {
            val bright = random.nextFloat() > 0.86f
            stars.add(
                Star(
                    x = random.nextFloat() * w,
                    y = random.nextFloat() * h,
                    radius = if (bright) random.nextFloat() * 1.9f + 1.1f else random.nextFloat() * 1.1f + 0.4f,
                    alpha = if (bright) 200 + random.nextInt(55) else 60 + random.nextInt(90),
                ),
            )
        }
        built = true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
        if (!built) buildStars(width, height)
        for (star in stars) {
            starPaint.color = Color.argb(star.alpha, 255, 255, 255)
            canvas.drawCircle(star.x, star.y, star.radius, starPaint)
        }
    }
}
