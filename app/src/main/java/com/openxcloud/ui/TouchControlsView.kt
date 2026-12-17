package com.openxcloud.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.openxcloud.input.GamepadFrame
import kotlin.math.hypot
import kotlin.math.min

/**
 * A touch pad laid over the stream: an analogue stick and ABXY on the left thumb's half, the same
 * six buttons as a controller on the right. It writes [GamepadFrame]s through the same handler as a
 * physical pad, so the input channel cannot tell them apart.
 */
@SuppressLint("ViewConstructor")
class TouchControlsView(
    context: Context,
    private val onFrame: (GamepadFrame) -> Unit,
) : View(context) {

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.parseColor("#66FFFFFF")
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#660B121B")
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#CC7BE33A")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = dp(16f)
        isFakeBoldText = true
    }
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#88121A2A")
    }

    private var stickX = 0f
    private var stickY = 0f
    private val pressed = mutableSetOf<String>()

    private val stickRadius = dp(54f)

    override fun onDraw(canvas: Canvas) {
        val stickCx = stickRadius + dp(20f)
        val stickCy = height - stickRadius - dp(20f)

        canvas.drawCircle(stickCx, stickCy, stickRadius, fillPaint)
        canvas.drawCircle(stickCx, stickCy, stickRadius, ringPaint)
        canvas.drawCircle(
            stickCx + stickX * stickRadius * 0.8f,
            stickCy + stickY * stickRadius * 0.8f,
            dp(18f),
            knobPaint,
        )

        val clusterCx = width - stickRadius - dp(20f)
        val clusterCy = height - stickRadius - dp(20f)
        val offset = dp(34f)
        drawButton(canvas, RectF(clusterCx - offset - dp(18f), clusterCy - dp(18f), clusterCx - offset + dp(18f), clusterCy + dp(18f)), "X")
        drawButton(canvas, RectF(clusterCx + offset - dp(18f), clusterCy - dp(18f), clusterCx + offset + dp(18f), clusterCy + dp(18f)), "B")
        drawButton(canvas, RectF(clusterCx - dp(18f), clusterCy - offset - dp(18f), clusterCx + dp(18f), clusterCy - offset + dp(18f)), "Y")
        drawButton(canvas, RectF(clusterCx - dp(18f), clusterCy + offset - dp(18f), clusterCx + dp(18f), clusterCy + offset + dp(18f)), "A")

        drawButton(canvas, RectF(width / 2f - dp(54f), height - dp(30f), width / 2f - dp(6f), height - dp(6f)), "VIEW")
        drawButton(canvas, RectF(width / 2f + dp(6f), height - dp(30f), width / 2f + dp(54f), height - dp(6f)), "MENU")
    }

    private fun drawButton(canvas: Canvas, box: RectF, label: String) {
        val active = pressed.contains(label)
        buttonPaint.color = Color.parseColor(if (active) "#CC7BE33A" else "#88121A2A")
        canvas.drawRoundRect(box, dp(12f), dp(12f), buttonPaint)
        canvas.drawText(
            label,
            box.centerX(),
            box.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f,
            textPaint,
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Unit
            else -> return false
        }

        pressed.clear()
        var stickPointer = -1
        for (i in 0 until event.pointerCount) {
            val x = event.getX(i)
            val y = event.getY(i)
            val stickCx = stickRadius + dp(20f)
            val stickCy = height - stickRadius - dp(20f)
            if (hypot(x - stickCx, y - stickCy) <= stickRadius * 1.35f && stickPointer < 0) {
                stickPointer = i
                val dx = (x - stickCx) / (stickRadius * 0.8f)
                val dy = (y - stickCy) / (stickRadius * 0.8f)
                val length = hypot(dx, dy)
                val scale = if (length > 1f) 1f / length else 1f
                stickX = dx * scale
                stickY = dy * scale
            }
            buttonAt(x, y)?.let { pressed.add(it) }
        }

        val moving = event.actionMasked == MotionEvent.ACTION_MOVE ||
            event.actionMasked == MotionEvent.ACTION_DOWN
        if (stickPointer < 0 && (moving || event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL)
        ) {
            stickX = 0f
            stickY = 0f
        }

        onFrame(
            GamepadFrame(
                a = pressed.contains("A"),
                b = pressed.contains("B"),
                x = pressed.contains("X"),
                y = pressed.contains("Y"),
                menu = pressed.contains("MENU"),
                view = pressed.contains("VIEW"),
                leftThumbX = stickX,
                leftThumbY = stickY,
            ),
        )
        invalidate()
        return true
    }

    private fun buttonAt(x: Float, y: Float): String? {
        val clusterCx = width - stickRadius - dp(20f)
        val clusterCy = height - stickRadius - dp(20f)
        val offset = dp(34f)
        val hitRadius = dp(26f)
        if (hypot(x - clusterCx - offset, y - clusterCy) <= hitRadius) return "B"
        if (hypot(x - clusterCx + offset, y - clusterCy) <= hitRadius) return "X"
        if (hypot(x - clusterCx, y - clusterCy - offset) <= hitRadius) return "Y"
        if (hypot(x - clusterCx, y - clusterCy + offset) <= hitRadius) return "A"
        if (x in (width / 2f - dp(54f))..(width / 2f - dp(6f)) && y >= height - dp(30f)) return "VIEW"
        if (x in (width / 2f + dp(6f))..(width / 2f + dp(54f)) && y >= height - dp(30f)) return "MENU"
        return null
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
