package com.openxcloud.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

/**
 * A sleigh crossing the shell now and then, in December only.
 *
 * It is drawn as text rather than as a shape: the emoji carry the sleigh, the reindeer and the man
 * themselves, and the platform's font gives them colour. The crossing picks its own height, speed
 * and direction each time, so it does not read as a loop.
 */
class SantaView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 30f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.LEFT
    }

    /** Trailing reindeer first, so the man leads where he is drawn. */
    private val team = "🦌🦌🦌🛷🎅"

    private var startMs = 0L
    private var crossingMs = 0L
    private var yFraction = 0.25f
    private var rightToLeft = false
    private var waitingUntil = 0L
    private var textWidth = 0f

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        schedule(now())
    }

    private fun now(): Long = SystemClock.uptimeMillis()

    private fun schedule(at: Long) {
        waitingUntil = at + Random.nextLong(14_000L, 34_000L)
        crossingMs = Random.nextLong(7_000L, 12_000L)
        yFraction = 0.12f + Random.nextFloat() * 0.35f
        rightToLeft = Random.nextBoolean()
        startMs = 0L
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val time = now()
        if (textWidth == 0f) textWidth = paint.measureText(team)
        if (startMs == 0L) {
            if (time >= waitingUntil) startMs = time else {
                if (isAttachedToWindow) postInvalidateOnAnimation()
                return
            }
        }

        val progress = ((time - startMs).toFloat() / crossingMs).coerceIn(0f, 1f)
        val travel = width + textWidth * 1.5f
        val x = if (rightToLeft) {
            width - (progress * travel) + textWidth * 0.25f
        } else {
            -textWidth + progress * travel
        }
        // A shallow arc, as if it were a little above the roofs.
        val y = height * yFraction + sin(progress * Math.PI.toFloat() * 2f) * 8f * resources.displayMetrics.density

        canvas.save()
        if (rightToLeft) {
            canvas.scale(-1f, 1f, x + textWidth / 2f, y)
        }
        canvas.drawText(team, x, y, paint)
        canvas.restore()

        if (progress >= 1f) {
            schedule(time)
        } else if (isAttachedToWindow) {
            postInvalidateOnAnimation()
        }
    }
}
