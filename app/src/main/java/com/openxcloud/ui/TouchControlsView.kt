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

/**
 * A touch pad laid over the stream, following the Switch/emulator preset: shoulders and triggers
 * at the top corners, a D-pad and the analogue sticks low on each side, ABXY on the right, and
 * Select/Start at the bottom. It writes [GamepadFrame]s through the same handler as a physical pad,
 * so the input channel cannot tell them apart.
 */
@SuppressLint("ViewConstructor")
class TouchControlsView(
    context: Context,
    private val onFrame: (GamepadFrame) -> Unit,
) : View(context) {

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        color = Color.parseColor("#997BE33A")
    }
    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#66101A26")
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#667BE33A")
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#B37BE33A")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E9EFF7")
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
    private val pressed = mutableSetOf<String>()

    private fun scale(): Float = minOf(padWidth, padHeight).toFloat()
    private fun stickRadius(): Float = scale() * 0.115f
    private fun leftStick(): Pair<Float, Float> = padWidth * 0.21f to padHeight * 0.58f
    private fun rightStick(): Pair<Float, Float> = padWidth * 0.72f to padHeight * 0.62f

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        padWidth = width
        padHeight = height
    }

    override fun onDraw(canvas: Canvas) {
        val (lsx, lsy) = leftStick()
        val (rsx, rsy) = rightStick()
        drawPill(canvas, pillRect(0.055f, 0.05f, 0.125f, 0.1f), "ZL", pressed.contains("ZL"))
        drawPill(canvas, pillRect(0.055f, 0.115f, 0.125f, 0.165f), "L", pressed.contains("L"))
        drawPill(canvas, pillRect(0.875f, 0.05f, 0.945f, 0.1f), "ZR", pressed.contains("ZR"))
        drawPill(canvas, pillRect(0.875f, 0.115f, 0.945f, 0.165f), "R", pressed.contains("R"))

        drawDpad(canvas, padWidth * 0.13f, padHeight * 0.33f, scale() * 0.028f)

        drawStick(canvas, lsx, lsy, stickRadius(), leftStickX, leftStickY)
        drawStick(canvas, rsx, rsy, stickRadius(), rightStickX, rightStickY)

        drawPill(canvas, pillRect(0.13f, 0.855f, 0.215f, 0.905f), "L3", pressed.contains("L3"))
        drawPill(canvas, pillRect(0.79f, 0.855f, 0.875f, 0.905f), "R3", pressed.contains("R3"))

        drawPill(canvas, pillRect(0.455f, 0.895f, 0.49f, 0.945f), "-", pressed.contains("VIEW"))
        drawPill(canvas, pillRect(0.51f, 0.895f, 0.545f, 0.945f), "+", pressed.contains("MENU"))

        val abxy = abxyCenters()
        drawPad(canvas, abxy["X"]!!.first, abxy["X"]!!.second, padWidth * 0.030f, "X", pressed.contains("X"))
        drawPad(canvas, abxy["Y"]!!.first, abxy["Y"]!!.second, padWidth * 0.030f, "Y", pressed.contains("Y"))
        drawPad(canvas, abxy["A"]!!.first, abxy["A"]!!.second, padWidth * 0.030f, "A", pressed.contains("A"))
        drawPad(canvas, abxy["B"]!!.first, abxy["B"]!!.second, padWidth * 0.030f, "B", pressed.contains("B"))

        drawPad(canvas, padWidth * 0.5f, padHeight * 0.06f, scale() * 0.032f, "⌂", pressed.contains("NEXUS"))
    }

    private fun pillRect(left: Float, top: Float, right: Float, bottom: Float): RectF = RectF(
        padWidth * left,
        padHeight * top,
        padWidth * right,
        padHeight * bottom,
    )

    private fun drawPill(canvas: Canvas, box: RectF, label: String, active: Boolean) {
        canvas.drawRoundRect(box, dp(14f), dp(14f), if (active) activePaint else platePaint)
        canvas.drawRoundRect(box, dp(14f), dp(14f), ringPaint)
        canvas.drawText(
            label,
            box.centerX(),
            box.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f,
            textPaint,
        )
    }

    private fun drawPad(canvas: Canvas, cx: Float, cy: Float, radius: Float, label: String, active: Boolean) {
        canvas.drawCircle(cx, cy, radius, if (active) activePaint else platePaint)
        canvas.drawCircle(cx, cy, radius, ringPaint)
        canvas.drawText(
            label,
            cx,
            cy - (textPaint.descent() + textPaint.ascent()) / 2f,
            textPaint,
        )
    }

    private fun drawStick(canvas: Canvas, cx: Float, cy: Float, radius: Float, x: Float, y: Float) {
        canvas.drawCircle(cx, cy, radius, platePaint)
        canvas.drawCircle(cx, cy, radius, ringPaint)
        canvas.drawCircle(cx + x * radius * 0.55f, cy + y * radius * 0.55f, radius * 0.42f, knobPaint)
    }

    private fun drawDpad(canvas: Canvas, cx: Float, cy: Float, arm: Float) {
        val r = arm * 0.9f
        drawArrow(canvas, cx, cy - arm, 0f, pressed.contains("UP"))
        drawArrow(canvas, cx, cy + arm, 180f, pressed.contains("DOWN"))
        drawArrow(canvas, cx - arm, cy, 270f, pressed.contains("LEFT"))
        drawArrow(canvas, cx + arm, cy, 90f, pressed.contains("RIGHT"))
        canvas.drawCircle(cx, cy, r * 0.35f, platePaint)
    }

    private fun drawArrow(canvas: Canvas, cx: Float, cy: Float, angle: Float, active: Boolean) {
        val r = dp(15f)
        canvas.drawCircle(cx, cy, r, if (active) activePaint else platePaint)
        canvas.drawCircle(cx, cy, r, ringPaint)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#E9EFF7")
        }
        val path = android.graphics.Path()
        val half = r * 0.42f
        val tip = r * 0.75f
        val radians = Math.toRadians(angle.toDouble())
        val dx = Math.cos(radians).toFloat()
        val dy = Math.sin(radians).toFloat()
        val px = -dy
        val py = dx
        path.moveTo(cx + dx * tip, cy + dy * tip)
        path.lineTo(cx - dx * half + px * half, cy - dy * half + py * half)
        path.lineTo(cx - dx * half - px * half, cy - dy * half - py * half)
        path.close()
        canvas.drawPath(path, paint)
    }

    private fun abxyCenters(): Map<String, Pair<Float, Float>> = mapOf(
        "X" to (padWidth * 0.905f to padHeight * 0.34f),
        "Y" to (padWidth * 0.82f to padHeight * 0.46f),
        "B" to (padWidth * 0.905f to padHeight * 0.58f),
        "A" to (padWidth * 0.965f to padHeight * 0.46f),
    )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Unit
            else -> return false
        }

        pressed.clear()
        var leftHeld = false
        var rightHeld = false

        for (i in 0 until event.pointerCount) {
            val x = event.getX(i)
            val y = event.getY(i)
            val (lsx, lsy) = leftStick()
            val (rsx, rsy) = rightStick()
            if (!leftHeld && hypot(x - lsx, y - lsy) <= stickRadius() * 1.25f) {
                leftHeld = true
                leftStickX = ((x - lsx) / (stickRadius() * 0.6f)).coerceIn(-1f, 1f)
                leftStickY = ((y - lsy) / (stickRadius() * 0.6f)).coerceIn(-1f, 1f)
                continue
            }
            if (!rightHeld && hypot(x - rsx, y - rsy) <= stickRadius() * 1.25f) {
                rightHeld = true
                rightStickX = ((x - rsx) / (stickRadius() * 0.6f)).coerceIn(-1f, 1f)
                rightStickY = ((y - rsy) / (stickRadius() * 0.6f)).coerceIn(-1f, 1f)
                continue
            }
            buttonAt(x, y)?.let { pressed.add(it) }
        }

        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL ||
            event.actionMasked == MotionEvent.ACTION_POINTER_UP
        ) {
            if (!leftHeld) {
                leftStickX = 0f
                leftStickY = 0f
            }
            if (!rightHeld) {
                rightStickX = 0f
                rightStickY = 0f
            }
        }
        if (!leftHeld && event.pointerCount == 1 && event.actionMasked == MotionEvent.ACTION_UP) {
            leftStickX = 0f
            leftStickY = 0f
        }
        if (!rightHeld && event.pointerCount == 1 && event.actionMasked == MotionEvent.ACTION_UP) {
            rightStickX = 0f
            rightStickY = 0f
        }

        onFrame(
            GamepadFrame(
                nexus = pressed.contains("NEXUS"),
                menu = pressed.contains("MENU"),
                view = pressed.contains("VIEW"),
                a = pressed.contains("A"),
                b = pressed.contains("B"),
                x = pressed.contains("X"),
                y = pressed.contains("Y"),
                dpadUp = pressed.contains("UP"),
                dpadDown = pressed.contains("DOWN"),
                dpadLeft = pressed.contains("LEFT"),
                dpadRight = pressed.contains("RIGHT"),
                leftShoulder = pressed.contains("L"),
                rightShoulder = pressed.contains("R"),
                leftThumb = pressed.contains("L3"),
                rightThumb = pressed.contains("R3"),
                leftThumbX = leftStickX,
                leftThumbY = leftStickY,
                rightThumbX = rightStickX,
                rightThumbY = rightStickY,
                leftTrigger = if (pressed.contains("ZL")) 1f else 0f,
                rightTrigger = if (pressed.contains("ZR")) 1f else 0f,
            ),
        )
        invalidate()
        return true
    }

    private fun buttonAt(x: Float, y: Float): String? {
        if (pillRect(0.055f, 0.05f, 0.125f, 0.1f).contains(x, y)) return "ZL"
        if (pillRect(0.055f, 0.115f, 0.125f, 0.165f).contains(x, y)) return "L"
        if (pillRect(0.875f, 0.05f, 0.945f, 0.1f).contains(x, y)) return "ZR"
        if (pillRect(0.875f, 0.115f, 0.945f, 0.165f).contains(x, y)) return "R"
        if (pillRect(0.13f, 0.855f, 0.215f, 0.905f).contains(x, y)) return "L3"
        if (pillRect(0.79f, 0.855f, 0.875f, 0.905f).contains(x, y)) return "R3"
        if (pillRect(0.455f, 0.895f, 0.49f, 0.945f).contains(x, y)) return "VIEW"
        if (pillRect(0.51f, 0.895f, 0.545f, 0.945f).contains(x, y)) return "MENU"

        val dpadX = padWidth * 0.13f
        val dpadY = padHeight * 0.33f
        val arm = scale() * 0.028f
        if (hypot(x - dpadX, y - (dpadY - arm)) <= dp(20f)) return "UP"
        if (hypot(x - dpadX, y - (dpadY + arm)) <= dp(20f)) return "DOWN"
        if (hypot(x - (dpadX - arm), y - dpadY) <= dp(20f)) return "LEFT"
        if (hypot(x - (dpadX + arm), y - dpadY) <= dp(20f)) return "RIGHT"

        val abxy = abxyCenters()
        val radius = padWidth * 0.040f
        abxy.forEach { (label, centre) ->
            if (hypot(x - centre.first, y - centre.second) <= radius) return label
        }
        if (hypot(x - padWidth * 0.5f, y - padHeight * 0.06f) <= scale() * 0.045f) return "NEXUS"
        return null
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
