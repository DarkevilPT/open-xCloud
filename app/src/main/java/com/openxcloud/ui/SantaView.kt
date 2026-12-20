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

    companion object {
        /** Frames per sprite sheet, and how fast they run: the source clip is 8 fps. */
        private const val FRAMES = 20
        private const val FRAME_MS = 125L
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }

    private var sheet: android.graphics.Bitmap? = null
    private var frameWidth = 0
    private var frameHeight = 0
    private val source = android.graphics.Rect()
    private val target = android.graphics.RectF()

    private var startMs = 0L
    private var crossingMs = 0L
    private var yFraction = 0.25f
    private var rightToLeft = false
    private var waitingUntil = 0L

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Decoded once, on first use: the sheet is only touched while a sleigh is on screen.
        runCatching {
            android.graphics.BitmapFactory.decodeResource(
                resources,
                com.openxcloud.R.drawable.santa_sheet,
            )
        }.onSuccess { bitmap ->
            sheet = bitmap
            frameWidth = bitmap.width / FRAMES
            frameHeight = bitmap.height
        }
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
        val sprite = sheet ?: return
        if (startMs == 0L) {
            if (time >= waitingUntil) startMs = time else {
                if (isAttachedToWindow) postInvalidateOnAnimation()
                return
            }
        }

        val progress = ((time - startMs).toFloat() / crossingMs).coerceIn(0f, 1f)
        // On screen the sleigh takes a fifth of the panel's height, whatever the sheet's size.
        val drawnHeight = height * 0.18f
        val drawnWidth = drawnHeight * frameWidth / frameHeight
        val travel = width + drawnWidth
        val x = if (rightToLeft) {
            width - progress * travel
        } else {
            -drawnWidth + progress * travel
        }
        // A shallow arc, as if it were a little above the roofs.
        val y = height * yFraction + sin(progress * Math.PI.toFloat() * 2f) * 8f * resources.displayMetrics.density

        val frame = ((time - startMs) / FRAME_MS).toInt() % FRAMES
        source.set(frame * frameWidth, 0, (frame + 1) * frameWidth, frameHeight)
        target.set(x, y - drawnHeight, x + drawnWidth, y)

        canvas.save()
        if (rightToLeft) {
            // The art faces right; flipping about the sprite's own centre turns it around.
            canvas.scale(-1f, 1f, x + drawnWidth / 2f, y - drawnHeight / 2f)
        }
        canvas.drawBitmap(sprite, source, target, paint)
        canvas.restore()

        if (progress >= 1f) {
            schedule(time)
        } else if (isAttachedToWindow) {
            postInvalidateOnAnimation()
        }
    }
}
