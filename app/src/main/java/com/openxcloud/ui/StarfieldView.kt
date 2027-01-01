package com.openxcloud.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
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
    private val glows = mutableListOf<Paint>()
    private val stars = mutableListOf<Star>()
    private var built = false

    private data class Star(val x: Float, val y: Float, val radius: Float, val alpha: Int)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        backgroundPaint.shader = LinearGradient(
            0f, 0f, w * 0.35f, h.toFloat(),
            intArrayOf(
                Skin.color("#070B14"),
                Skin.color("#0B1024"),
                Skin.color("#080A16"),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        buildGlows(w, h)
        buildStars(w, h)
    }

    /** Ambient colour fields under the canvas for Liquid Glass and OpenGamepadUI. */
    private fun buildGlows(w: Int, h: Int) {
        glows.clear()
        if ((!Skin.glass && !Skin.openGamepadUi) || w <= 0 || h <= 0) return
        fun add(cx: Float, cy: Float, radius: Float, colour: Int) {
            glows.add(
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        cx, cy, radius,
                        intArrayOf(colour, Color.TRANSPARENT),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }
        if (Skin.openGamepadUi) {
            add(w * 0.12f, h * 0.10f, w * 0.72f, Color.argb(24, 189, 147, 249))
            add(w * 0.88f, h * 0.86f, w * 0.74f, Color.argb(18, 255, 121, 198))
            return
        }
        add(w * 0.18f, h * 0.12f, w * 0.75f, Color.argb(38, 46, 140, 176))
        add(w * 0.88f, h * 0.78f, w * 0.8f, Color.argb(34, 86, 66, 170))
        add(w * 0.42f, h * 1.02f, w * 0.7f, Color.argb(24, 46, 150, 96))
    }

    private fun buildStars(w: Int, h: Int) {
        stars.clear()
        if (Skin.openGamepadUi) {
            built = true
            return
        }
        if (w <= 0 || h <= 0) return
        val random = Random(7)
        val count = ((w * h / 4200) * if (Skin.glass) 0.45f else 1f).toInt().coerceIn(60, 900)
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
        for (glow in glows) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), glow)
        if (!built) buildStars(width, height)
        for (star in stars) {
            starPaint.color = Color.argb(star.alpha, 255, 255, 255)
            canvas.drawCircle(star.x, star.y, star.radius, starPaint)
        }
    }
}
