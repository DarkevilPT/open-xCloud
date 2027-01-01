package com.openxcloud.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

/**
 * Drifting and twinkling stars over the shell outside December, mirroring [SnowView].
 *
 * The view never takes touches, so the library underneath stays responsive while stars drift past.
 * Animation pauses automatically when detached from the window so a backgrounded app stays quiet.
 */
class FallingStarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    companion object {
        private const val STARS = 78
        private const val SHOOT_INTERVAL_MS = 5_200L
        private const val SHOOT_DURATION_MS = 850L
    }

    private class StarMote(
        var x: Float,
        var y: Float,
        var radius: Float,
        var speed: Float,
        var sway: Float,
        var phase: Float,
        var twinkleSpeed: Float,
        var baseAlpha: Int,
        var sparkle: Boolean,
        var tintIndex: Int,
    )

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val shootPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val stars = ArrayList<StarMote>(STARS)
    private var lastFrameMs = 0L

    private var shootStartMs = 0L
    private var nextShootMs = 0L
    private var shootX0 = 0f
    private var shootY0 = 0f
    private var shootDx = 0f
    private var shootDy = 0f

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val now = SystemClock.uptimeMillis()
        lastFrameMs = now
        nextShootMs = now + 2_200L
        shootStartMs = 0L
        postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        sprinkle(w, h)
    }

    private fun sprinkle(width: Int, height: Int) {
        stars.clear()
        if (width <= 0 || height <= 0) return
        repeat(STARS) { index ->
            val sparkle = index % 3 == 0
            stars.add(
                StarMote(
                    x = Random.nextFloat() * width,
                    y = Random.nextFloat() * height,
                    radius = (if (sparkle) 1.35f + Random.nextFloat() * 1.45f else 0.7f + Random.nextFloat() * 1.5f) * density,
                    speed = (20f + Random.nextFloat() * 44f) * density,
                    sway = (6f + Random.nextFloat() * 18f) * density,
                    phase = Random.nextFloat() * Math.PI.toFloat() * 2f,
                    twinkleSpeed = 1.6f + Random.nextFloat() * 2.4f,
                    baseAlpha = if (sparkle) 125 + Random.nextInt(115) else 65 + Random.nextInt(115),
                    sparkle = sparkle,
                    tintIndex = index % 5,
                ),
            )
        }
    }

    private fun starRgb(tintIndex: Int): Int = if (Skin.neon) {
        when (tintIndex) {
            0 -> 0xFF79C6
            1 -> 0xBD93F9
            2 -> 0x8BE9FD
            else -> 0xF8F8F2
        }
    } else {
        when (tintIndex) {
            0 -> 0xCDE6FF
            1 -> 0xFFF3C4
            else -> 0xFFFFFF
        }
    }

    private fun scheduleShoot(now: Long) {
        if (width <= 0 || height <= 0) return
        shootStartMs = now
        shootX0 = width * (0.08f + Random.nextFloat() * 0.62f)
        shootY0 = height * (0.03f + Random.nextFloat() * 0.28f)
        val len = (110f + Random.nextFloat() * 95f) * density
        shootDx = len
        shootDy = len * (0.42f + Random.nextFloat() * 0.25f)
        nextShootMs = now + SHOOT_INTERVAL_MS + Random.nextLong(2_800L)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val delta = ((now - lastFrameMs).coerceIn(0L, 48L)) / 1000f
        lastFrameMs = now
        val seconds = now / 1000f

        stars.forEach { star ->
            star.y += star.speed * delta
            if (star.y - star.radius * 3f > height) {
                star.y = -star.radius * 3f
                star.x = Random.nextFloat() * width
            }
            val drift = sin(seconds * 0.75f + star.phase) * star.sway
            val cx = star.x + drift
            val cy = star.y
            val twinkle = 0.52f + 0.48f * sin(seconds * star.twinkleSpeed + star.phase)
            val alpha = (star.baseAlpha * twinkle).toInt().coerceIn(20, 255)
            val rgb = starRgb(star.tintIndex)

            if (star.sparkle) {
                paint.color = ((alpha / 4) shl 24) or rgb
                canvas.drawCircle(cx, cy, star.radius * 2.2f, paint)

                val arm = star.radius * (1.85f + 0.65f * twinkle)
                rayPaint.strokeWidth = (0.75f + 0.35f * twinkle) * density
                rayPaint.color = ((alpha * 3 / 4) shl 24) or rgb
                canvas.drawLine(cx - arm, cy, cx + arm, cy, rayPaint)
                canvas.drawLine(cx, cy - arm, cx, cy + arm, rayPaint)

                paint.color = (alpha shl 24) or 0xFFFFFF
                canvas.drawCircle(cx, cy, star.radius * 0.72f, paint)
            } else {
                paint.color = (alpha shl 24) or rgb
                canvas.drawCircle(cx, cy, star.radius, paint)
            }
        }

        // Occasional gentle shooting star across the upper sky
        if (shootStartMs == 0L && now >= nextShootMs) {
            scheduleShoot(now)
        }
        if (shootStartMs > 0L) {
            val progress = (now - shootStartMs).toFloat() / SHOOT_DURATION_MS
            if (progress >= 1f) {
                shootStartMs = 0L
            } else {
                val headX = shootX0 + shootDx * progress
                val headY = shootY0 + shootDy * progress
                val tail = (progress - 0.28f).coerceAtLeast(0f)
                val tailX = shootX0 + shootDx * tail
                val tailY = shootY0 + shootDy * tail
                val fade = sin(progress * Math.PI.toFloat()).coerceIn(0f, 1f)
                val headAlpha = (fade * 210f).toInt().coerceIn(0, 255)
                val rgb = if (Skin.neon) 0xFF79C6 else 0xE8F4FF
                shootPaint.strokeWidth = 1.8f * density
                shootPaint.shader = LinearGradient(
                    tailX, tailY, headX, headY,
                    rgb,
                    (headAlpha shl 24) or 0xFFFFFF,
                    Shader.TileMode.CLAMP,
                )
                canvas.drawLine(tailX, tailY, headX, headY, shootPaint)
                shootPaint.shader = null
            }
        }

        if (isAttachedToWindow) postInvalidateOnAnimation()
    }
}
