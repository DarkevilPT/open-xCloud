package com.openxcloud.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import java.util.Calendar
import kotlin.math.sin
import kotlin.random.Random

/**
 * Snow over the shell, in December only.
 *
 * It draws and nothing else: the view never takes a touch, so the library underneath keeps working
 * while it falls. The animation stops as soon as the view leaves the window, so a backgrounded app
 * is not kept awake by a flake.
 */
class SnowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    companion object {
        /** The month this belongs to; outside it the view is not even built. */
        fun isInSeason(): Boolean = Calendar.getInstance().get(Calendar.MONTH) == Calendar.DECEMBER

        private const val FLAKES = 90
    }

    private class Flake(
        var x: Float,
        var y: Float,
        var radius: Float,
        var speed: Float,
        var sway: Float,
        var phase: Float,
        var alpha: Int,
    )

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flakes = ArrayList<Flake>(FLAKES)
    private var lastFrameMs = 0L

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrameMs = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        sprinkle(w, h)
    }

    private fun sprinkle(width: Int, height: Int) {
        flakes.clear()
        if (width <= 0 || height <= 0) return
        repeat(FLAKES) {
            flakes.add(
                Flake(
                    x = Random.nextFloat() * width,
                    y = Random.nextFloat() * height,
                    radius = (0.8f + Random.nextFloat() * 2.4f) * density,
                    speed = (28f + Random.nextFloat() * 62f) * density,
                    sway = (8f + Random.nextFloat() * 22f) * density,
                    phase = Random.nextFloat() * Math.PI.toFloat() * 2f,
                    alpha = (70 + Random.nextInt(140)),
                ),
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val delta = ((now - lastFrameMs).coerceIn(0L, 48L)) / 1000f
        lastFrameMs = now
        val seconds = now / 1000f

        flakes.forEach { flake ->
            flake.y += flake.speed * delta
            if (flake.y - flake.radius > height) {
                flake.y = -flake.radius * 2f
                flake.x = Random.nextFloat() * width
            }
            val drift = sin(seconds * 0.9f + flake.phase) * flake.sway
            paint.color = (flake.alpha shl 24) or 0xFFFFFF
            canvas.drawCircle(flake.x + drift, flake.y, flake.radius, paint)
        }
        if (isAttachedToWindow) postInvalidateOnAnimation()
    }

    /** On a sleeping machine there is no season to celebrate. */
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
    }
}
