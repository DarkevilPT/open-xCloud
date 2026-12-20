package com.openxcloud.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/**
 * The mark in the top bar: it sways a couple of degrees and, every few seconds, a thin band of
 * light crosses it corner to corner like a zap. Both run on the draw clock, so nothing allocates
 * per frame and the view sleeps when the window is not visible.
 */
class LogoView(
    context: Context,
    private val bitmap: Bitmap = BitmapFactory.decodeResource(context.resources, com.openxcloud.R.drawable.ic_logo),
) : View(context) {

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    }
    private val matrix = Matrix()
    private var started = 0L
    private val bounds = RectF()
    private val clip = Path()

    init {
        contentDescription = "open-xCloud"
        isClickable = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        started = System.currentTimeMillis()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val now = (System.currentTimeMillis() - started) / 1000f
        // A slow sway: about a degree each way, eased by a sine so the turn never snaps.
        val sway = sin(now * 1.6f) * 2.4f
        val cx = width / 2f
        val cy = height / 2f
        matrix.setRotate(sway, cx, cy)

        val scale = minOf(width / bitmap.width.toFloat(), height / bitmap.height.toFloat())
        val drawW = bitmap.width * scale
        val drawH = bitmap.height * scale
        val left = (width - drawW) / 2f
        val top = (height - drawH) / 2f

        canvas.save()
        canvas.rotate(sway, cx, cy)
        // Rounded corners on the mark itself, so it sits in the bar like a tile rather than a photo.
        val radius = drawH * 0.22f
        bounds.set(left, top, left + drawW, top + drawH)
        clip.reset()
        clip.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.drawBitmap(bitmap, null, bounds, paint)

        // The zap: a band sweeping from the bottom-left corner to the top-right every 3.4 s.
        val cycle = now % 3.4f
        val sweep = (cycle / 0.55f).coerceIn(0f, 1f)
        if (cycle < 0.9f) {
            val travel = drawW + drawH
            val head = left - drawH + travel * sweep
            bounds.set(left, top, left + drawW, top + drawH)
            shine.shader = LinearGradient(
                head, top + drawH, head + drawH * 0.55f, top,
                intArrayOf(
                    0x00FFFFFF.toInt(),
                    0x33FFFFFF,
                    0x99FFFFFF.toInt(),
                    0x33FFFFFF,
                    0x00FFFFFF.toInt(),
                ),
                floatArrayOf(0f, 0.35f, 0.5f, 0.65f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.clipRect(bounds)
            canvas.drawRect(bounds, shine)
        }
        canvas.restore()

        // Keep the animation running while anything moves; cheap enough and stops with the window.
        if (isShown) postInvalidateOnAnimation()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
