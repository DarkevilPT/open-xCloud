package com.openxcloud.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.openxcloud.input.GamepadFrame
import kotlin.math.hypot

/**
 * The on-screen controller over the game picture, laid out as an Xbox pad: triggers and shoulders
 * at the top corners, D-pad and left stick on the left, ABXY and the right stick on the right, the
 * stick buttons beside them, View and Menu at the bottom, and a small controller at the top centre
 * that puts the pad away again.
 *
 * It writes [GamepadFrame]s through the same handler as a physical pad, so the input channel cannot
 * tell them apart, and the two sources merge.
 */
@SuppressLint("ViewConstructor")
class TouchControlsView(
    context: Context,
    scalePercent: Int,
    opacityPercent: Int,
    private val onFrame: (GamepadFrame) -> Unit,
    private val onHide: () -> Unit,
) : View(context) {

    private val scale = scalePercent.coerceIn(60, 140) / 100f
    private val alpha = (opacityPercent.coerceIn(20, 100) * 255 / 100)

    private val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(alpha / 3, 16, 26, 38)
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        color = Color.argb(alpha, 0x7B, 0xE3, 0x3A)
    }
    private val active = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(alpha * 2 / 5, 0x7B, 0xE3, 0x3A)
    }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(alpha * 3 / 4, 0x7B, 0xE3, 0x3A)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(alpha, 233, 239, 247)
        textAlign = Paint.Align.CENTER
        textSize = dp(15f)
        isFakeBoldText = true
    }

    private var padWidth = 0
    private var padHeight = 0
    private var leftStickX = 0f
    private var leftStickY = 0f
    private var rightStickX = 0f
    private var rightStickY = 0f
    private val held = mutableSetOf<String>()

    private fun unit(): Float = minOf(padWidth, padHeight).toFloat() * scale
    private fun stickRadius(): Float = unit() * 0.115f
    private fun leftStick(): Pair<Float, Float> = padWidth * 0.19f to padHeight * 0.70f
    private fun rightStick(): Pair<Float, Float> = padWidth * 0.81f to padHeight * 0.70f
    private fun dpadCenter(): Pair<Float, Float> = padWidth * 0.135f to padHeight * 0.38f
    private fun abxyCenter(): Pair<Float, Float> = padWidth * 0.865f to padHeight * 0.38f

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        padWidth = width
        padHeight = height
    }

    override fun onDraw(canvas: Canvas) {
        val (lsx, lsy) = leftStick()
        val (rsx, rsy) = rightStick()

        drawPill(canvas, pill(0.030f, 0.030f, 0.115f, 0.080f), "LT", held.contains("LT"))
        drawPill(canvas, pill(0.030f, 0.095f, 0.120f, 0.145f), "LB", held.contains("LB"))
        drawPill(canvas, pill(0.880f, 0.030f, 0.965f, 0.080f), "RT", held.contains("RT"))
        drawPill(canvas, pill(0.875f, 0.095f, 0.965f, 0.145f), "RB", held.contains("RB"))

        drawDpad(canvas)
        drawStick(canvas, lsx, lsy, stickRadius(), leftStickX, leftStickY)
        drawStick(canvas, rsx, rsy, stickRadius(), rightStickX, rightStickY)

        drawPill(canvas, pill(0.130f, 0.900f, 0.200f, 0.950f), "L3", held.contains("L3"))
        drawPill(canvas, pill(0.800f, 0.900f, 0.870f, 0.950f), "R3", held.contains("R3"))
        drawPill(canvas, pill(0.430f, 0.910f, 0.470f, 0.955f), "◄", held.contains("VIEW"))
        drawPill(canvas, pill(0.530f, 0.910f, 0.570f, 0.955f), "►", held.contains("MENU"))

        val abxy = abxyCentres()
        val padRadius = unit() * 0.040f
        abxy.forEach { (name, centre) ->
            drawPad(canvas, centre.first, centre.second, padRadius, name, held.contains(name))
        }

        drawPad(canvas, padWidth * 0.5f, padHeight * 0.048f, unit() * 0.030f, "◉", false)
    }

    private fun pill(left: Float, top: Float, right: Float, bottom: Float): RectF = RectF(
        padWidth * left,
        padHeight * top,
        padWidth * right,
        padHeight * bottom,
    )

    private fun drawPill(canvas: Canvas, box: RectF, text: String, pressed: Boolean) {
        canvas.drawRoundRect(box, dp(12f), dp(12f), if (pressed) active else plate)
        canvas.drawRoundRect(box, dp(12f), dp(12f), ring)
        canvas.drawText(text, box.centerX(), box.centerY() - (label.descent() + label.ascent()) / 2f, label)
    }

    private fun drawPad(canvas: Canvas, cx: Float, cy: Float, radius: Float, text: String, pressed: Boolean) {
        canvas.drawCircle(cx, cy, radius, if (pressed) active else plate)
        canvas.drawCircle(cx, cy, radius, ring)
        canvas.drawText(text, cx, cy - (label.descent() + label.ascent()) / 2f, label)
    }

    private fun drawStick(canvas: Canvas, cx: Float, cy: Float, radius: Float, x: Float, y: Float) {
        canvas.drawCircle(cx, cy, radius, plate)
        canvas.drawCircle(cx, cy, radius, ring)
        canvas.drawCircle(cx + x * radius * 0.55f, cy + y * radius * 0.55f, radius * 0.44f, knob)
    }

    private fun drawDpad(canvas: Canvas) {
        val (cx, cy) = dpadCenter()
        val arm = unit() * 0.062f
        val r = unit() * 0.030f
        drawPad(canvas, cx, cy - arm, r, "▲", held.contains("UP"))
        drawPad(canvas, cx, cy + arm, r, "▼", held.contains("DOWN"))
        drawPad(canvas, cx - arm, cy, r, "◀", held.contains("LEFT"))
        drawPad(canvas, cx + arm, cy, r, "▶", held.contains("RIGHT"))
    }

    private fun abxyCentres(): Map<String, Pair<Float, Float>> {
        val (cx, cy) = abxyCenter()
        val offset = unit() * 0.070f
        return mapOf(
            "X" to (cx to cy - offset),
            "Y" to (cx - offset to cy),
            "B" to (cx to cy + offset),
            "A" to (cx + offset to cy),
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Unit
            else -> return false
        }

        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            hypot(event.x - padWidth * 0.5f, event.y - padHeight * 0.048f) <= unit() * 0.05f
        ) {
            onHide()
            return true
        }

        held.clear()
        var leftHeld = false
        var rightHeld = false

        for (i in 0 until event.pointerCount) {
            val x = event.getX(i)
            val y = event.getY(i)
            val (lsx, lsy) = leftStick()
            val (rsx, rsy) = rightStick()
            if (!leftHeld && hypot(x - lsx, y - lsy) <= stickRadius() * 1.3f) {
                leftHeld = true
                leftStickX = ((x - lsx) / (stickRadius() * 0.6f)).coerceIn(-1f, 1f)
                leftStickY = ((y - lsy) / (stickRadius() * 0.6f)).coerceIn(-1f, 1f)
                continue
            }
            if (!rightHeld && hypot(x - rsx, y - rsy) <= stickRadius() * 1.3f) {
                rightHeld = true
                rightStickX = ((x - rsx) / (stickRadius() * 0.6f)).coerceIn(-1f, 1f)
                rightStickY = ((y - rsy) / (stickRadius() * 0.6f)).coerceIn(-1f, 1f)
                continue
            }
            buttonAt(x, y)?.let { held.add(it) }
        }

        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            leftStickX = 0f
            leftStickY = 0f
            rightStickX = 0f
            rightStickY = 0f
        } else {
            if (!leftHeld) {
                leftStickX = 0f
                leftStickY = 0f
            }
            if (!rightHeld) {
                rightStickX = 0f
                rightStickY = 0f
            }
        }

        onFrame(
            GamepadFrame(
                menu = held.contains("MENU"),
                view = held.contains("VIEW"),
                a = held.contains("A"),
                b = held.contains("B"),
                x = held.contains("X"),
                y = held.contains("Y"),
                dpadUp = held.contains("UP"),
                dpadDown = held.contains("DOWN"),
                dpadLeft = held.contains("LEFT"),
                dpadRight = held.contains("RIGHT"),
                leftShoulder = held.contains("LB"),
                rightShoulder = held.contains("RB"),
                leftThumb = held.contains("L3"),
                rightThumb = held.contains("R3"),
                leftThumbX = leftStickX,
                leftThumbY = leftStickY,
                rightThumbX = rightStickX,
                rightThumbY = rightStickY,
                leftTrigger = if (held.contains("LT")) 1f else 0f,
                rightTrigger = if (held.contains("RT")) 1f else 0f,
            ),
        )
        invalidate()
        return true
    }

    private fun buttonAt(x: Float, y: Float): String? {
        val hit = unit() * 0.05f
        if (pill(0.030f, 0.030f, 0.115f, 0.080f).contains(x, y)) return "LT"
        if (pill(0.030f, 0.095f, 0.120f, 0.145f).contains(x, y)) return "LB"
        if (pill(0.880f, 0.030f, 0.965f, 0.080f).contains(x, y)) return "RT"
        if (pill(0.875f, 0.095f, 0.965f, 0.145f).contains(x, y)) return "RB"
        if (pill(0.130f, 0.900f, 0.200f, 0.950f).contains(x, y)) return "L3"
        if (pill(0.800f, 0.900f, 0.870f, 0.950f).contains(x, y)) return "R3"
        if (pill(0.430f, 0.910f, 0.470f, 0.955f).contains(x, y)) return "VIEW"
        if (pill(0.530f, 0.910f, 0.570f, 0.955f).contains(x, y)) return "MENU"

        val (dcx, dcy) = dpadCenter()
        val arm = unit() * 0.062f
        if (hypot(x - dcx, y - (dcy - arm)) <= hit) return "UP"
        if (hypot(x - dcx, y - (dcy + arm)) <= hit) return "DOWN"
        if (hypot(x - (dcx - arm), y - dcy) <= hit) return "LEFT"
        if (hypot(x - (dcx + arm), y - dcy) <= hit) return "RIGHT"

        val radius = unit() * 0.050f
        abxyCentres().forEach { (name, centre) ->
            if (hypot(x - centre.first, y - centre.second) <= radius) return name
        }
        return null
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
