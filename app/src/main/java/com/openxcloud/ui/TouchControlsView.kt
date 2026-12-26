package com.openxcloud.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.openxcloud.input.GamepadFrame
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The on-screen controller over the game picture with three visual themes:
 * - **Xbox Controller** ([classic] = true): glossy 3D ABXY jewel buttons, Xbox Series X|S hybrid
 *   faceted 8-way D-pad, concave obsidian analog sticks with metallic rest collar & Xbox-green
 *   active deflection glow, contoured triggers with analog pressure bars, and vector View / Xbox
 *   Nexus Guide / Menu buttons.
 * - **Generic Glass** (default when ![classic] && ![ornate]): neutral frosted dark glass with
 *   crisp white strokes, unified 8-way D-pad, and luminous white active highlights.
 * - **Rune** ([ornate] = true): ornamented brass-and-cyan classic theme.
 *
 * Supports true multi-touch pointer-ID locking for sticks and the 8-way slideable D-pad, radial
 * 360-degree stick clamping with deadzone rescaling, and double-tap-and-hold L3/R3 on either stick.
 */
@SuppressLint("ViewConstructor")
class TouchControlsView(
    context: Context,
    layout: Map<String, PadElement>,
    scalePercent: Int,
    opacityPercent: Int,
    private val editing: Boolean,
    private val doneLabel: String,
    private val resetLabel: String,
    private val onFrame: (GamepadFrame) -> Unit,
    private val onHide: () -> Unit,
    private val onEdited: (Map<String, PadElement>) -> Unit,
    private val onDone: () -> Unit,
    private val snapToEdges: Boolean = true,
    private val gridPercent: Int = 0,
    private val tint: Int = 0xFFF2F6FC.toInt(),
    private val ornate: Boolean = false,
    private val classic: Boolean = false,
    finish: String = "DEFAULT",
    private val idleHideSeconds: Int = 0,
    private val onGuide: () -> Unit = {},
    private val deadzone: Float = TouchPad.STICK_DEADZONE_DEFAULT,
) : View(context) {

    private val scale = scalePercent.coerceIn(20, 140) / 100f
    private val opacityFraction = opacityPercent.coerceIn(5, 100) / 100f
    private val elements = LinkedHashMap(layout)
    private val finishMode = finish.uppercase()

    private val finishFilter: ColorMatrixColorFilter? = if (finishMode == "DEFAULT") {
        null
    } else {
        val matrix = ColorMatrix().apply {
            if (finishMode == "WHITE") {
                setSaturation(0f)
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1.9f, 0f, 0f, 0f, 40f,
                            0f, 1.9f, 0f, 0f, 40f,
                            0f, 0f, 1.9f, 0f, 40f,
                            0f, 0f, 0f, 1f, 0f,
                        ),
                    ),
                )
            } else {
                setSaturation(0.3f)
            }
        }
        ColorMatrixColorFilter(matrix)
    }

    private fun makePaint(block: Paint.() -> Unit): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            block()
            if (finishFilter != null) colorFilter = finishFilter
        }

    private val fillPaint = makePaint { style = Paint.Style.FILL }
    private val strokePaint = makePaint {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val shadowPaint = makePaint {
        style = Paint.Style.FILL
        color = Color.argb(95, 0, 0, 0)
    }
    private val labelPaint = makePaint {
        color = Color.argb(245, 240, 245, 252)
        textAlign = Paint.Align.CENTER
        textSize = dp(14f)
        isFakeBoldText = true
    }
    private val haloPaint = makePaint {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        color = if (classic) XBOX_GREEN else tint
    }

    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(60, 255, 255, 255)
    }
    private val selectionGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Skin.color("#4CC2FF")
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Skin.color("#E60B121B")
    }
    private val barBtnFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(190, 22, 31, 46)
    }
    private val barBtnStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
        color = XBOX_GREEN
    }
    private val barText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 236, 242, 249)
        textAlign = Paint.Align.CENTER
        textSize = dp(13.5f)
        isFakeBoldText = true
    }

    private val runeEdge = makePaint {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.argb(255, 0x3A, 0xD2, 0xE8)
    }
    private val runeBrass = makePaint {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
        color = Color.argb(255, 0xC0, 0x8A, 0x5A)
    }
    private val runeStud = makePaint {
        style = Paint.Style.FILL
        color = Color.argb(255, 0xC0, 0x8A, 0x5A)
    }
    private val runeDeep = makePaint {
        style = Paint.Style.FILL
        color = Color.argb(184, 8, 14, 22)
    }
    private val runeActive = makePaint {
        style = Paint.Style.FILL
        color = Color.argb(115, 0x3A, 0xD2, 0xE8)
    }

    private val tmpRect = RectF()
    private val tmpPath = Path()
    private val tmpPath2 = Path()

    private val idleHandler = Handler(Looper.getMainLooper())
    private var hiddenByIdle = false
    private val idleFade = Runnable {
        if (!editing && held.isEmpty() && dragging == null &&
            leftStickPointerId == MotionEvent.INVALID_POINTER_ID &&
            rightStickPointerId == MotionEvent.INVALID_POINTER_ID &&
            dpadPointerId == MotionEvent.INVALID_POINTER_ID
        ) {
            fadeOut()
        }
    }

    private var padWidth = 0
    private var padHeight = 0

    private var leftStickX = 0f
    private var leftStickY = 0f
    private var rightStickX = 0f
    private var rightStickY = 0f
    private var leftStickPointerId = MotionEvent.INVALID_POINTER_ID
    private var rightStickPointerId = MotionEvent.INVALID_POINTER_ID
    private var dpadPointerId = MotionEvent.INVALID_POINTER_ID

    private var lastLeftStickTapMs = 0L
    private var lastRightStickTapMs = 0L
    private var leftStickThumbLocked = false
    private var rightStickThumbLocked = false

    /** Locks each touching finger to the discrete button it landed on until that finger lifts,
     *  so slight thumb drift during a long press never releases or switches the button. */
    private val buttonPointers = HashMap<Int, String>()
    private val held = mutableSetOf<String>()
    private val pressedAt = HashMap<String, Long>()

    private var dragging: String? = null
    private var lastDragX = 0f
    private var lastDragY = 0f
    private var selected: String? = null

    private fun scheduleIdleHide() {
        idleHandler.removeCallbacks(idleFade)
        if (idleHideSeconds > 0 && !editing) {
            idleHandler.postDelayed(idleFade, idleHideSeconds * 1000L)
        }
    }

    private fun fadeOut() {
        hiddenByIdle = true
        animate().alpha(0f).setDuration(220).start()
    }

    private fun applyOpacity() {
        alpha = opacityFraction
    }

    private fun revealIfHidden(): Boolean {
        val wasHidden = hiddenByIdle
        hiddenByIdle = false
        animate().alpha(opacityFraction).setDuration(140).start()
        return wasHidden
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyOpacity()
        hiddenByIdle = false
        scheduleIdleHide()
    }

    override fun onDetachedFromWindow() {
        idleHandler.removeCallbacks(idleFade)
        clearAllInput()
        super.onDetachedFromWindow()
    }

    private fun clearAllInput() {
        held.clear()
        buttonPointers.clear()
        leftStickX = 0f
        leftStickY = 0f
        rightStickX = 0f
        rightStickY = 0f
        leftStickPointerId = MotionEvent.INVALID_POINTER_ID
        rightStickPointerId = MotionEvent.INVALID_POINTER_ID
        dpadPointerId = MotionEvent.INVALID_POINTER_ID
        leftStickThumbLocked = false
        rightStickThumbLocked = false
    }

    private fun unit(): Float = minOf(padWidth, padHeight).toFloat() * scale
    private fun element(id: String): PadElement = elements[id] ?: TouchPad.initial()[id]!!
    private fun centre(id: String): Pair<Float, Float> {
        val e = element(id)
        return padWidth * e.x to padHeight * e.y
    }

    private fun triggerRect(id: String): RectF {
        val e = element(id)
        val (cx, cy) = centre(id)
        val isTrigger = id == "LT" || id == "RT"
        val halfW = unit() * (if (isTrigger) 0.072f else 0.064f) * e.size
        val halfH = unit() * (if (isTrigger) 0.034f else 0.028f) * e.size
        return RectF(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
    }

    private fun systemRadius(id: String): Float = when (id) {
        "GUIDE" -> unit() * 0.039f * element(id).size
        "L3", "R3" -> unit() * 0.034f * element(id).size
        else -> unit() * 0.032f * element(id).size
    }

    private fun stickRadius(id: String): Float = unit() * 0.112f * element(id).size
    private fun padRadius(id: String): Float = unit() * 0.044f * element(id).size
    private fun dpadRadius(id: String): Float = unit() * 0.112f * element(id).size

    private fun abxyButtons(id: String): Map<String, Pair<Float, Float>> =
        TouchPad.abxyPositions(element(id), padWidth, padHeight, unit())

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        padWidth = width
        padHeight = height
    }

    // ------------------------------------------------------------------ Drawing

    override fun onDraw(canvas: Canvas) {
        if (padWidth <= 0 || padHeight <= 0) return
        if (editing && gridPercent > 0) drawGuides(canvas)

        drawTrigger(canvas, triggerRect("LT"), "LT", held.contains("LT"), "LT", isTrigger = true)
        drawTrigger(canvas, triggerRect("LB"), "LB", held.contains("LB"), "LB", isTrigger = false)
        drawTrigger(canvas, triggerRect("RT"), "RT", held.contains("RT"), "RT", isTrigger = true)
        drawTrigger(canvas, triggerRect("RB"), "RB", held.contains("RB"), "RB", isTrigger = false)

        drawDpad(canvas)

        drawStick(canvas, "LSTICK", leftStickX, leftStickY, leftStickPointerId != MotionEvent.INVALID_POINTER_ID, leftStickThumbLocked)
        drawStick(canvas, "RSTICK", rightStickX, rightStickY, rightStickPointerId != MotionEvent.INVALID_POINTER_ID, rightStickThumbLocked)

        val abxy = abxyButtons("ABXY")
        val faceR = padRadius("ABXY")
        listOf("Y", "X", "B", "A").forEach { name ->
            val pos = abxy[name]!!
            drawFaceButton(canvas, pos.first, pos.second, faceR, name, held.contains(name))
        }

        drawSystemOrb(canvas, "L3", "LS", held.contains("L3") || leftStickThumbLocked)
        drawSystemOrb(canvas, "R3", "RS", held.contains("R3") || rightStickThumbLocked)

        drawSystemOrb(canvas, "VIEW", "", held.contains("VIEW"))
        drawSystemOrb(canvas, "GUIDE", "", held.contains("GUIDE"))
        drawSystemOrb(canvas, "MENU", "", held.contains("MENU"))

        if (!editing) {
            drawHidePill(canvas)
        } else {
            drawEditorBar(canvas)
        }

        val now = SystemClock.uptimeMillis()
        pressedAt.entries.removeAll { now - it.value > PRESS_BLOOM_MS }
        if (editing || pressedAt.isNotEmpty()) postInvalidateOnAnimation()
    }

    private fun drawHidePill(canvas: Canvas) {
        val cx = padWidth * 0.5f
        val cy = padHeight * 0.044f
        val halfW = dp(18f)
        val halfH = dp(11f)
        tmpRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        fillPaint.shader = null
        fillPaint.color = Color.argb(115, 11, 15, 22)
        canvas.drawRoundRect(tmpRect, halfH, halfH, fillPaint)
        strokePaint.color = Color.argb(95, 255, 255, 255)
        strokePaint.strokeWidth = dp(1.1f)
        canvas.drawRoundRect(tmpRect, halfH, halfH, strokePaint)
        val s = dp(4.5f)
        strokePaint.color = Color.argb(210, 235, 242, 250)
        strokePaint.strokeWidth = dp(1.6f)
        canvas.drawLine(cx - s, cy - s * 0.35f, cx, cy + s * 0.45f, strokePaint)
        canvas.drawLine(cx, cy + s * 0.45f, cx + s, cy - s * 0.35f, strokePaint)
    }

    private fun drawBloom(canvas: Canvas, id: String, cx: Float, cy: Float, radius: Float) {
        val started = pressedAt[id] ?: return
        val progress = (SystemClock.uptimeMillis() - started) / PRESS_BLOOM_MS.toFloat()
        if (progress >= 1f) return
        val baseColor = if (classic) XBOX_GREEN else if (ornate) RUNE_CYAN else tint
        haloPaint.color = Color.argb(
            ((1f - progress) * 165f).toInt().coerceIn(0, 255),
            Color.red(baseColor),
            Color.green(baseColor),
            Color.blue(baseColor),
        )
        haloPaint.strokeWidth = dp(1.6f + 2.4f * progress)
        canvas.drawCircle(cx, cy, radius * (1f + 0.25f * progress), haloPaint)
    }

    private fun markPressed(id: String) {
        if (pressedAt[id] == null) pressedAt[id] = SystemClock.uptimeMillis()
    }

    private fun drawTrigger(
        canvas: Canvas,
        box: RectF,
        text: String,
        pressed: Boolean,
        id: String,
        isTrigger: Boolean,
    ) {
        if (ornate) {
            drawRunePill(canvas, box, text, pressed, id)
            return
        }
        val rad = if (isTrigger) box.height() * 0.38f else box.height() * 0.5f
        drawBloom(canvas, id, box.centerX(), box.centerY(), maxOf(box.width(), box.height()) * 0.54f)

        tmpRect.set(box.left, box.top + dp(2.2f), box.right, box.bottom + dp(2.2f))
        canvas.drawRoundRect(tmpRect, rad, rad, shadowPaint)

        val (topCol, botCol) = when {
            classic && pressed -> Color.argb(232, 0x2E, 0x8E, 0x28) to Color.argb(240, 0x16, 0x52, 0x14)
            classic -> Color.argb(214, 0x23, 0x2A, 0x35) to Color.argb(232, 0x10, 0x14, 0x1B)
            pressed -> Color.argb(135, 0xDC, 0xE8, 0xF8) to Color.argb(108, 0x9F, 0xB4, 0xCC)
            else -> Color.argb(134, 0x0B, 0x10, 0x18) to Color.argb(118, 0x05, 0x08, 0x0D)
        }
        fillPaint.shader = LinearGradient(0f, box.top, 0f, box.bottom, topCol, botCol, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, rad, rad, fillPaint)
        fillPaint.shader = null

        if (classic) {
            strokePaint.color = Color.argb(if (pressed) 95 else 55, 255, 255, 255)
            strokePaint.strokeWidth = dp(1f)
            canvas.drawLine(box.left + rad, box.top + dp(1.2f), box.right - rad, box.top + dp(1.2f), strokePaint)
        }

        strokePaint.color = when {
            editing && selected == id -> Skin.color("#4CC2FF")
            classic && pressed -> XBOX_GREEN
            classic -> Color.argb(if (isTrigger) 155 else 118, 0x7B, 0xE3, 0x3A)
            pressed -> Color.argb(245, 255, 255, 255)
            else -> Color.argb(122, Color.red(tint), Color.green(tint), Color.blue(tint))
        }
        strokePaint.strokeWidth = dp(if (pressed) 2.0f else 1.4f)
        canvas.drawRoundRect(box, rad, rad, strokePaint)

        labelPaint.textSize = (box.height() * 0.34f).coerceAtLeast(dp(11f))
        labelPaint.color = if (pressed) Color.WHITE else Color.argb(240, 236, 243, 252)
        val labelY = if (isTrigger) box.centerY() - box.height() * 0.08f else box.centerY()
        canvas.drawText(text, box.centerX(), labelY - (labelPaint.descent() + labelPaint.ascent()) / 2f, labelPaint)

        if (isTrigger) {
            val barW = box.width() * 0.56f
            val barH = dp(3.2f)
            val barY = box.bottom - box.height() * 0.22f
            tmpRect.set(box.centerX() - barW * 0.5f, barY - barH * 0.5f, box.centerX() + barW * 0.5f, barY + barH * 0.5f)
            fillPaint.color = when {
                pressed && classic -> XBOX_GREEN
                pressed -> Color.argb(240, 255, 255, 255)
                else -> Color.argb(48, 255, 255, 255)
            }
            canvas.drawRoundRect(tmpRect, barH * 0.5f, barH * 0.5f, fillPaint)
        }
    }

    private fun drawFaceButton(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        name: String,
        pressed: Boolean,
    ) {
        if (ornate) {
            drawRunePad(canvas, cx, cy, radius, name, pressed, "ABXY")
            return
        }
        drawBloom(canvas, name, cx, cy, radius)
        canvas.drawCircle(cx, cy + dp(2.4f), radius, shadowPaint)

        if (classic) {
            val (topRgb, botRgb, rimRgb, litRgb) = when (name) {
                "A" -> Quad(0xFF52C24Au.toInt(), 0xFF226E24u.toInt(), 0xFF90F27Eu.toInt(), 0xFF6EF062u.toInt())
                "B" -> Quad(0xFFE85044u.toInt(), 0xFF92231Bu.toInt(), 0xFFFF968Cu.toInt(), 0xFFFF6B5Eu.toInt())
                "X" -> Quad(0xFF328FE6u.toInt(), 0xFF164E8Fu.toInt(), 0xFF86C8FFu.toInt(), 0xFF52ADFFu.toInt())
                else -> Quad(0xFFF0B82Eu.toInt(), 0xFF9E6B0Eu.toInt(), 0xFFFFE385u.toInt(), 0xFFFFD24Cu.toInt())
            }
            val topCol = withAlpha(if (pressed) litRgb else topRgb, if (pressed) 250 else 224)
            val botCol = withAlpha(if (pressed) topRgb else botRgb, if (pressed) 250 else 238)
            fillPaint.shader = LinearGradient(cx, cy - radius, cx, cy + radius, topCol, botCol, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, radius, fillPaint)
            fillPaint.shader = null

            fillPaint.color = Color.argb(if (pressed) 68 else 48, 255, 255, 255)
            tmpRect.set(cx - radius * 0.56f, cy - radius * 0.82f, cx + radius * 0.56f, cy - radius * 0.16f)
            canvas.drawOval(tmpRect, fillPaint)

            strokePaint.color = if (pressed) Color.WHITE else withAlpha(rimRgb, 205)
            strokePaint.strokeWidth = dp(if (pressed) 2.3f else 1.6f)
            canvas.drawCircle(cx, cy, radius, strokePaint)

            labelPaint.textSize = (radius * 0.72f).coerceAtLeast(dp(13f))
            labelPaint.color = if (name == "Y" && pressed) Color.rgb(24, 20, 12) else Color.WHITE
            canvas.drawText(name, cx, cy - (labelPaint.descent() + labelPaint.ascent()) / 2f, labelPaint)
        } else {
            val topCol = if (pressed) Color.argb(145, 0xE6, 0xF0, 0xFC) else Color.argb(136, 0x0D, 0x13, 0x1D)
            val botCol = if (pressed) Color.argb(110, 0xA8, 0xBE, 0xD6) else Color.argb(120, 0x06, 0x0A, 0x10)
            fillPaint.shader = LinearGradient(cx, cy - radius, cx, cy + radius, topCol, botCol, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, radius, fillPaint)
            fillPaint.shader = null

            strokePaint.color = if (pressed) {
                Color.WHITE
            } else {
                Color.argb(124, Color.red(tint), Color.green(tint), Color.blue(tint))
            }
            strokePaint.strokeWidth = dp(if (pressed) 2.2f else 1.5f)
            canvas.drawCircle(cx, cy, radius, strokePaint)

            labelPaint.textSize = (radius * 0.72f).coerceAtLeast(dp(13f))
            labelPaint.color = Color.WHITE
            canvas.drawText(name, cx, cy - (labelPaint.descent() + labelPaint.ascent()) / 2f, labelPaint)
        }
    }

    private fun drawDpad(canvas: Canvas) {
        val (cx, cy) = centre("DPAD")
        val rad = dpadRadius("DPAD")
        val upOn = held.contains("UP")
        val dnOn = held.contains("DOWN")
        val ltOn = held.contains("LEFT")
        val rtOn = held.contains("RIGHT")
        val anyOn = upOn || dnOn || ltOn || rtOn

        if (ornate) {
            val arm = rad * 0.62f
            val r = rad * 0.30f
            drawRunePad(canvas, cx, cy - arm, r, "▲", upOn, "DPAD")
            drawRunePad(canvas, cx, cy + arm, r, "▼", dnOn, "DPAD")
            drawRunePad(canvas, cx - arm, cy, r, "◀", ltOn, "DPAD")
            drawRunePad(canvas, cx + arm, cy, r, "▶", rtOn, "DPAD")
            return
        }

        drawBloom(canvas, "DPAD", cx, cy, rad)

        if (classic) {
            val dishR = rad * 0.94f
            fillPaint.shader = null
            fillPaint.color = Color.argb(126, 0x0B, 0x0E, 0x14)
            canvas.drawCircle(cx, cy, dishR, fillPaint)
            strokePaint.color = Color.argb(56, 255, 255, 255)
            strokePaint.strokeWidth = dp(1.2f)
            canvas.drawCircle(cx, cy, dishR, strokePaint)

            val dIn = rad * 0.44f
            val dOut = rad * 0.74f
            strokePaint.color = Color.argb(46, 255, 255, 255)
            strokePaint.strokeWidth = dp(1.1f)
            canvas.drawLine(cx - dIn, cy - dIn, cx - dOut, cy - dOut, strokePaint)
            canvas.drawLine(cx + dIn, cy - dIn, cx + dOut, cy - dOut, strokePaint)
            canvas.drawLine(cx - dIn, cy + dIn, cx - dOut, cy + dOut, strokePaint)
            canvas.drawLine(cx + dIn, cy + dIn, cx + dOut, cy + dOut, strokePaint)
        }

        val halfArmLen = rad * 0.94f
        val halfArmW = rad * 0.34f
        val cornerR = rad * 0.16f
        tmpPath.reset()
        tmpPath.addRoundRect(
            cx - halfArmLen, cy - halfArmW, cx + halfArmLen, cy + halfArmW,
            cornerR, cornerR, Path.Direction.CW,
        )
        tmpPath2.reset()
        tmpPath2.addRoundRect(
            cx - halfArmW, cy - halfArmLen, cx + halfArmW, cy + halfArmLen,
            cornerR, cornerR, Path.Direction.CW,
        )
        tmpPath.op(tmpPath2, Path.Op.UNION)

        canvas.save()
        canvas.translate(0f, dp(2.2f))
        canvas.drawPath(tmpPath, shadowPaint)
        canvas.restore()

        val (topCol, botCol) = if (classic) {
            Color.argb(228, 0x23, 0x2A, 0x34) to Color.argb(242, 0x11, 0x15, 0x1C)
        } else {
            Color.argb(136, 0x0B, 0x10, 0x18) to Color.argb(120, 0x05, 0x08, 0x0D)
        }
        fillPaint.shader = LinearGradient(cx, cy - halfArmLen, cx, cy + halfArmLen, topCol, botCol, Shader.TileMode.CLAMP)
        canvas.drawPath(tmpPath, fillPaint)
        fillPaint.shader = null

        strokePaint.color = when {
            editing && selected == "DPAD" -> Skin.color("#4CC2FF")
            classic && anyOn -> Color.argb(215, 0x7B, 0xE3, 0x3A)
            classic -> Color.argb(126, 0xA6, 0xB8, 0xCC)
            anyOn -> Color.argb(220, 255, 255, 255)
            else -> Color.argb(120, Color.red(tint), Color.green(tint), Color.blue(tint))
        }
        strokePaint.strokeWidth = dp(1.4f)
        canvas.drawPath(tmpPath, strokePaint)

        strokePaint.color = when {
            anyOn && classic -> Color.argb(230, 0x7B, 0xE3, 0x3A)
            anyOn -> Color.argb(230, 255, 255, 255)
            else -> Color.argb(68, 255, 255, 255)
        }
        strokePaint.strokeWidth = dp(1.5f)
        canvas.drawCircle(cx, cy, rad * 0.17f, strokePaint)

        val triD = rad * 0.64f
        val triH = rad * 0.19f
        val triW = rad * 0.17f
        val inactiveInk = Color.argb(200, 0xE4, 0xEE, 0xF8)
        val activeInk = if (classic) XBOX_GREEN else Color.WHITE

        drawTriangle(canvas, cx, cy - triD - triH * 0.55f, cx - triW, cy - triD + triH * 0.45f, cx + triW, cy - triD + triH * 0.45f, if (upOn) activeInk else inactiveInk)
        drawTriangle(canvas, cx, cy + triD + triH * 0.55f, cx - triW, cy + triD - triH * 0.45f, cx + triW, cy + triD - triH * 0.45f, if (dnOn) activeInk else inactiveInk)
        drawTriangle(canvas, cx - triD - triH * 0.55f, cy, cx - triD + triH * 0.45f, cy - triW, cx - triD + triH * 0.45f, cy + triW, if (ltOn) activeInk else inactiveInk)
        drawTriangle(canvas, cx + triD + triH * 0.55f, cy, cx + triD - triH * 0.45f, cy - triW, cx + triD - triH * 0.45f, cy + triW, if (rtOn) activeInk else inactiveInk)
    }

    private fun drawTriangle(
        canvas: Canvas,
        x1: Float, y1: Float,
        x2: Float, y2: Float,
        x3: Float, y3: Float,
        color: Int,
    ) {
        tmpPath.reset()
        tmpPath.moveTo(x1, y1)
        tmpPath.lineTo(x2, y2)
        tmpPath.lineTo(x3, y3)
        tmpPath.close()
        fillPaint.shader = null
        fillPaint.color = color
        canvas.drawPath(tmpPath, fillPaint)
    }

    private fun drawStick(
        canvas: Canvas,
        id: String,
        x: Float,
        y: Float,
        activeTouch: Boolean,
        thumbLocked: Boolean,
    ) {
        val (cx, cy) = centre(id)
        val radius = stickRadius(id)
        if (ornate) {
            drawRuneStick(canvas, id, cx, cy, radius, x, y)
            return
        }

        val deflected = activeTouch || thumbLocked || x != 0f || y != 0f
        drawBloom(canvas, id, cx, cy, radius)

        fillPaint.shader = null
        fillPaint.color = if (classic) {
            Color.argb(156, 0x0B, 0x0F, 0x16)
        } else {
            Color.argb(86, 0x06, 0x0A, 0x10)
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        strokePaint.color = Color.argb(34, 255, 255, 255)
        strokePaint.strokeWidth = dp(1f)
        canvas.drawCircle(cx, cy, radius * 0.68f, strokePaint)

        val rIn = radius * 0.74f
        val rOut = radius * 0.88f
        strokePaint.color = when {
            classic && deflected -> Color.argb(175, 0x7B, 0xE3, 0x3A)
            classic -> Color.argb(74, 0xC2, 0xD0, 0xE0)
            deflected -> Color.argb(165, 255, 255, 255)
            else -> Color.argb(66, 255, 255, 255)
        }
        strokePaint.strokeWidth = dp(1.5f)
        canvas.drawLine(cx, cy - rIn, cx, cy - rOut, strokePaint)
        canvas.drawLine(cx, cy + rIn, cx, cy + rOut, strokePaint)
        canvas.drawLine(cx - rIn, cy, cx - rOut, cy, strokePaint)
        canvas.drawLine(cx + rIn, cy, cx + rOut, cy, strokePaint)

        strokePaint.color = when {
            editing && selected == id -> Skin.color("#4CC2FF")
            classic && deflected -> XBOX_GREEN
            classic -> Color.argb(128, 0x8F, 0xA2, 0xB8)
            deflected -> Color.argb(235, 255, 255, 255)
            else -> Color.argb(114, Color.red(tint), Color.green(tint), Color.blue(tint))
        }
        strokePaint.strokeWidth = dp(if (deflected) 2.1f else 1.4f)
        canvas.drawCircle(cx, cy, radius, strokePaint)

        val knobR = radius * 0.44f
        val maxTravel = (radius - knobR) * 0.88f
        val kx = cx + x * maxTravel
        val ky = cy + y * maxTravel

        canvas.drawCircle(kx, ky + dp(2.4f), knobR, shadowPaint)

        val (kTop, kBot) = when {
            classic && deflected -> Color.argb(246, 0x3B, 0x46, 0x56) to Color.argb(248, 0x14, 0x18, 0x20)
            classic -> Color.argb(238, 0x2D, 0x35, 0x42) to Color.argb(246, 0x14, 0x18, 0x20)
            deflected -> Color.argb(214, 255, 255, 255) to Color.argb(196, 0xC2, 0xD2, 0xE4)
            else -> Color.argb(166, 0xD8, 0xE2, 0xEE) to Color.argb(148, 0x96, 0xA6, 0xB8)
        }
        fillPaint.shader = LinearGradient(kx, ky - knobR, kx, ky + knobR, kTop, kBot, Shader.TileMode.CLAMP)
        canvas.drawCircle(kx, ky, knobR, fillPaint)
        fillPaint.shader = null

        strokePaint.color = when {
            classic && deflected -> XBOX_GREEN
            classic -> Color.argb(148, 0x8F, 0xA2, 0xB8)
            deflected -> Color.argb(238, 255, 255, 255)
            else -> Color.argb(138, 255, 255, 255)
        }
        strokePaint.strokeWidth = dp(if (classic) 2.0f else 1.4f)
        canvas.drawCircle(kx, ky, knobR, strokePaint)

        fillPaint.color = if (classic) Color.argb(176, 0x0E, 0x12, 0x18) else Color.argb(46, 255, 255, 255)
        canvas.drawCircle(kx, ky, knobR * 0.62f, fillPaint)
        strokePaint.color = if (thumbLocked && classic) {
            XBOX_GREEN
        } else {
            Color.argb(if (classic) 56 else 72, 255, 255, 255)
        }
        strokePaint.strokeWidth = dp(if (thumbLocked) 1.6f else 1.0f)
        canvas.drawCircle(kx, ky, knobR * 0.62f, strokePaint)
    }

    private fun drawSystemOrb(canvas: Canvas, id: String, text: String, pressed: Boolean) {
        val (cx, cy) = centre(id)
        val radius = systemRadius(id)
        if (ornate) {
            drawRunePad(canvas, cx, cy, radius, text, pressed, id)
            if (id == "VIEW") drawViewGlyph(canvas, cx, cy, radius * 0.9f)
            else if (id == "MENU") drawMenuGlyph(canvas, cx, cy, radius * 0.9f)
            else if (id == "GUIDE") drawXboxNexusGlyph(canvas, cx, cy, radius * 0.85f, Color.WHITE, RUNE_CYAN)
            return
        }

        val isGuide = id == "GUIDE"
        drawBloom(canvas, id, cx, cy, radius)
        canvas.drawCircle(cx, cy + dp(2f), radius, shadowPaint)

        val (topCol, botCol) = when {
            isGuide && classic -> Color.argb(232, 0x1D, 0x29, 0x20) to Color.argb(244, 0x0C, 0x12, 0x0E)
            pressed && classic -> Color.argb(232, 0x2E, 0x8E, 0x28) to Color.argb(242, 0x16, 0x52, 0x14)
            classic -> Color.argb(214, 0x21, 0x27, 0x32) to Color.argb(234, 0x0F, 0x13, 0x1A)
            pressed -> Color.argb(145, 0xE6, 0xF0, 0xFC) to Color.argb(110, 0xA8, 0xBE, 0xD6)
            else -> Color.argb(136, 0x0D, 0x13, 0x1D) to Color.argb(120, 0x06, 0x0A, 0x10)
        }
        fillPaint.shader = LinearGradient(cx, cy - radius, cx, cy + radius, topCol, botCol, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius, fillPaint)
        fillPaint.shader = null

        strokePaint.color = when {
            editing && selected == id -> Skin.color("#4CC2FF")
            isGuide && classic -> XBOX_GREEN
            pressed && classic -> XBOX_GREEN
            classic -> Color.argb(132, 0x90, 0xA4, 0xBA)
            pressed -> Color.WHITE
            else -> Color.argb(122, Color.red(tint), Color.green(tint), Color.blue(tint))
        }
        strokePaint.strokeWidth = dp(if ((isGuide && classic) || pressed) 2.0f else 1.3f)
        canvas.drawCircle(cx, cy, radius, strokePaint)

        when (id) {
            "VIEW" -> drawViewGlyph(canvas, cx, cy, radius * 1.15f)
            "MENU" -> drawMenuGlyph(canvas, cx, cy, radius * 1.15f)
            "GUIDE" -> {
                if (classic) {
                    drawXboxNexusGlyph(canvas, cx, cy, radius * 1.56f, Color.rgb(0x8A, 0xF4, 0x52), Color.argb(110, 0x7B, 0xE3, 0x3A))
                } else {
                    labelPaint.textSize = (radius * 0.68f).coerceAtLeast(dp(11.5f))
                    labelPaint.color = Color.WHITE
                    canvas.drawText("G", cx, cy - (labelPaint.descent() + labelPaint.ascent()) / 2f, labelPaint)
                }
            }
            else -> {
                labelPaint.textSize = (radius * 0.64f).coerceAtLeast(dp(10.5f))
                labelPaint.color = if (pressed) Color.WHITE else Color.argb(242, 0xF2, 0xF7, 0xFD)
                canvas.drawText(text, cx, cy - (labelPaint.descent() + labelPaint.ascent()) / 2f, labelPaint)
            }
        }
    }

    private fun drawViewGlyph(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        val s = size / 24f
        val x0 = cx - 12f * s
        val y0 = cy - 12f * s
        strokePaint.color = Color.argb(240, 0xF2, 0xF7, 0xFD)
        strokePaint.strokeWidth = (1.85f * s).coerceAtLeast(dp(1.2f))
        canvas.drawLine(x0 + 5.2f * s, y0 + 6.2f * s, x0 + 14.0f * s, y0 + 6.2f * s, strokePaint)
        canvas.drawLine(x0 + 5.2f * s, y0 + 6.2f * s, x0 + 5.2f * s, y0 + 13.8f * s, strokePaint)
        canvas.drawLine(x0 + 5.2f * s, y0 + 13.8f * s, x0 + 8.4f * s, y0 + 13.8f * s, strokePaint)
        canvas.drawLine(x0 + 14.0f * s, y0 + 6.2f * s, x0 + 14.0f * s, y0 + 9.4f * s, strokePaint)
        canvas.drawRect(x0 + 10.0f * s, y0 + 10.4f * s, x0 + 18.8f * s, y0 + 18.0f * s, strokePaint)
    }

    private fun drawMenuGlyph(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        val s = size / 24f
        val x0 = cx - 12f * s
        val y0 = cy - 12f * s
        strokePaint.color = Color.argb(240, 0xF2, 0xF7, 0xFD)
        strokePaint.strokeWidth = (2.1f * s).coerceAtLeast(dp(1.4f))
        canvas.drawLine(x0 + 5.5f * s, y0 + 7.2f * s, x0 + 18.5f * s, y0 + 7.2f * s, strokePaint)
        canvas.drawLine(x0 + 5.5f * s, y0 + 12.0f * s, x0 + 18.5f * s, y0 + 12.0f * s, strokePaint)
        canvas.drawLine(x0 + 5.5f * s, y0 + 16.8f * s, x0 + 18.5f * s, y0 + 16.8f * s, strokePaint)
    }

    private fun drawXboxNexusGlyph(canvas: Canvas, cx: Float, cy: Float, size: Float, xInk: Int, ringInk: Int) {
        val r = size * 0.42f
        strokePaint.color = ringInk
        strokePaint.strokeWidth = (size * 0.055f).coerceAtLeast(dp(1.1f))
        canvas.drawCircle(cx, cy, r, strokePaint)

        strokePaint.color = xInk
        strokePaint.strokeWidth = (size * 0.105f).coerceAtLeast(dp(2.0f))
        val d = r * 0.58f
        tmpPath.reset()
        tmpPath.moveTo(cx - d, cy - d)
        tmpPath.quadTo(cx, cy - r * 0.08f, cx + d, cy + d)
        canvas.drawPath(tmpPath, strokePaint)

        tmpPath.reset()
        tmpPath.moveTo(cx + d, cy - d)
        tmpPath.quadTo(cx, cy - r * 0.08f, cx - d, cy + d)
        canvas.drawPath(tmpPath, strokePaint)
    }

    // -------------------------------------------------------------- Rune theme

    private fun drawRunePill(canvas: Canvas, box: RectF, text: String, pressed: Boolean, id: String) {
        drawBloom(canvas, id, box.centerX(), box.centerY(), maxOf(box.width(), box.height()) * 0.62f)
        val radius = box.height() / 2f
        canvas.drawRoundRect(box, radius, radius, if (pressed) runeActive else runeDeep)
        canvas.drawRoundRect(box, radius, radius, runeEdge)
        tmpRect.set(box)
        tmpRect.inset(dp(3f), dp(3f))
        canvas.drawRoundRect(tmpRect, radius, radius, runeBrass)
        canvas.drawCircle(box.left + radius * 0.55f, box.centerY(), dp(1.6f), runeStud)
        canvas.drawCircle(box.right - radius * 0.55f, box.centerY(), dp(1.6f), runeStud)
        if (text.isNotEmpty()) {
            labelPaint.textSize = dp(13.5f)
            labelPaint.color = Color.WHITE
            canvas.drawText(text, box.centerX(), box.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2f, labelPaint)
        }
    }

    private fun drawRunePad(canvas: Canvas, cx: Float, cy: Float, radius: Float, text: String, pressed: Boolean, id: String) {
        drawBloom(canvas, id, cx, cy, radius)
        canvas.drawCircle(cx, cy, radius, if (pressed) runeActive else runeDeep)
        canvas.drawCircle(cx, cy, radius, runeEdge)
        canvas.drawCircle(cx, cy, radius * 0.86f, runeBrass)
        val tip = radius * 1.16f
        val half = radius * 0.16f
        for (i in 0 until 4) {
            val angle = Math.PI / 2 * i
            val px = cx + (tip * cos(angle)).toFloat()
            val py = cy + (tip * sin(angle)).toFloat()
            val left = angle + Math.PI / 2
            tmpPath.reset()
            tmpPath.moveTo(px, py)
            tmpPath.lineTo((px + half * cos(left)).toFloat(), (py + half * sin(left)).toFloat())
            tmpPath.lineTo((px - half * cos(left)).toFloat(), (py - half * sin(left)).toFloat())
            tmpPath.close()
            canvas.drawPath(tmpPath, runeStud)
        }
        for (i in 0 until 4) {
            val angle = Math.PI / 4 + Math.PI / 2 * i
            canvas.drawCircle(
                cx + (radius * 1.02f * cos(angle)).toFloat(),
                cy + (radius * 1.02f * sin(angle)).toFloat(),
                dp(1.7f),
                runeStud,
            )
        }
        if (text.isNotEmpty()) {
            labelPaint.textSize = (radius * 0.70f).coerceAtLeast(dp(12f))
            labelPaint.color = Color.WHITE
            canvas.drawText(text, cx, cy - (labelPaint.descent() + labelPaint.ascent()) / 2f, labelPaint)
        }
    }

    private fun drawRuneStick(canvas: Canvas, id: String, cx: Float, cy: Float, radius: Float, x: Float, y: Float) {
        drawBloom(canvas, id, cx, cy, radius)
        canvas.drawCircle(cx, cy, radius, runeDeep)
        canvas.drawCircle(cx, cy, radius, runeEdge)
        canvas.drawCircle(cx, cy, radius * 0.93f, runeBrass)
        canvas.drawCircle(cx, cy, radius * 0.84f, runeEdge)
        for (i in 0 until 12) {
            val angle = Math.PI / 6 * i
            val inner = radius * 0.70f
            val outer = radius * 0.80f
            canvas.drawLine(
                cx + (inner * cos(angle)).toFloat(),
                cy + (inner * sin(angle)).toFloat(),
                cx + (outer * cos(angle)).toFloat(),
                cy + (outer * sin(angle)).toFloat(),
                runeBrass,
            )
        }
        val knobRadius = radius * 0.44f
        val maxTravel = (radius - knobRadius) * 0.86f
        val kx = cx + x * maxTravel
        val ky = cy + y * maxTravel
        canvas.drawCircle(kx, ky, knobRadius, runeDeep)
        canvas.drawCircle(kx, ky, knobRadius, runeEdge)
        canvas.drawCircle(kx, ky, knobRadius * 0.72f, runeBrass)
    }

    // ------------------------------------------------------------ Editor Chrome

    private fun drawGuides(canvas: Canvas) {
        val step = gridPercent / 100f
        var f = step
        while (f < 1f) {
            canvas.drawLine(padWidth * f, 0f, padWidth * f, padHeight.toFloat(), guide)
            canvas.drawLine(0f, padHeight * f, padWidth.toFloat(), padHeight * f, guide)
            f += step
        }
        val margin = dp(6f)
        tmpRect.set(margin, margin, padWidth - margin, padHeight - margin)
        canvas.drawRoundRect(tmpRect, dp(14f), dp(14f), guide)
    }

    private fun drawEditorBar(canvas: Canvas) {
        val height = padHeight * 0.10f
        canvas.drawRect(0f, 0f, padWidth.toFloat(), height, barPaint)
        selected?.let { id ->
            val pct = String.format(java.util.Locale.US, "%.0f", element(id).size * 100)
            canvas.drawText(
                id + "  " + pct + "%",
                padWidth * 0.42f,
                height / 2f - (barText.descent() + barText.ascent()) / 2f,
                barText,
            )
        }
        drawBarButton(canvas, RectF(padWidth * 0.76f, height * 0.18f, padWidth * 0.88f, height * 0.82f), "−")
        drawBarButton(canvas, RectF(padWidth * 0.885f, height * 0.18f, padWidth * 0.985f, height * 0.82f), "＋")
        drawBarButton(canvas, RectF(padWidth * 0.02f, height * 0.18f, padWidth * 0.14f, height * 0.82f), resetLabel)
        drawBarButton(canvas, RectF(padWidth * 0.60f, height * 0.18f, padWidth * 0.73f, height * 0.82f), doneLabel)
        selected?.let { outline(canvas, it) }
    }

    private fun drawBarButton(canvas: Canvas, box: RectF, text: String) {
        canvas.drawRoundRect(box, dp(10f), dp(10f), barBtnFill)
        canvas.drawRoundRect(box, dp(10f), dp(10f), barBtnStroke)
        canvas.drawText(text, box.centerX(), box.centerY() - (barText.descent() + barText.ascent()) / 2f, barText)
    }

    private fun outline(canvas: Canvas, id: String) {
        val pulse = 0.5f + 0.5f * sin(SystemClock.uptimeMillis() / 420.0).toFloat()
        selectionGlow.alpha = (70 + 90 * pulse).toInt()
        selectionGlow.strokeWidth = dp(2f + 1.4f * pulse)
        when (id) {
            "LSTICK", "RSTICK" -> {
                val (cx, cy) = centre(id)
                canvas.drawCircle(cx, cy, stickRadius(id) * 1.15f, selectionGlow)
            }
            "ABXY" -> {
                val (cx, cy) = centre(id)
                canvas.drawCircle(cx, cy, unit() * 0.158f * element(id).size, selectionGlow)
            }
            "DPAD" -> {
                val (cx, cy) = centre(id)
                canvas.drawCircle(cx, cy, dpadRadius(id) * 1.12f, selectionGlow)
            }
            "VIEW", "GUIDE", "MENU", "L3", "R3" -> {
                val (cx, cy) = centre(id)
                canvas.drawCircle(cx, cy, systemRadius(id) * 1.24f, selectionGlow)
            }
            else -> {
                tmpRect.set(triggerRect(id))
                tmpRect.inset(-dp(3f), -dp(3f))
                canvas.drawRoundRect(tmpRect, dp(14f), dp(14f), selectionGlow)
            }
        }
    }

    // -------------------------------------------------------- Touch & Physics

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Unit
            else -> return false
        }

        if (editing) return handleEditorTouch(event)

        if (action == MotionEvent.ACTION_DOWN) {
            if (revealIfHidden()) {
                scheduleIdleHide()
                return true
            }
        }
        scheduleIdleHide()

        if (action == MotionEvent.ACTION_DOWN &&
            hypot(event.x - padWidth * 0.5f, event.y - padHeight * 0.044f) <= dp(26f)
        ) {
            clearAllInput()
            onFrame(GamepadFrame())
            onHide()
            return true
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            clearAllInput()
            onFrame(GamepadFrame())
            invalidate()
            return true
        }

        val now = SystemClock.uptimeMillis()

        val liftedIndex = if (action == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
        if (liftedIndex >= 0) {
            val liftedId = event.getPointerId(liftedIndex)
            if (liftedId == leftStickPointerId) {
                leftStickPointerId = MotionEvent.INVALID_POINTER_ID
                leftStickThumbLocked = false
                leftStickX = 0f
                leftStickY = 0f
            }
            if (liftedId == rightStickPointerId) {
                rightStickPointerId = MotionEvent.INVALID_POINTER_ID
                rightStickThumbLocked = false
                rightStickX = 0f
                rightStickY = 0f
            }
            if (liftedId == dpadPointerId) {
                dpadPointerId = MotionEvent.INVALID_POINTER_ID
            }
            buttonPointers.remove(liftedId)
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val downIdx = event.actionIndex
            val downId = event.getPointerId(downIdx)
            val dx = event.getX(downIdx)
            val dy = event.getY(downIdx)

            val (lsx, lsy) = centre("LSTICK")
            val (rsx, rsy) = centre("RSTICK")
            val (dpx, dpy) = centre("DPAD")
            val (gx, gy) = centre("GUIDE")

            when {
                leftStickPointerId == MotionEvent.INVALID_POINTER_ID &&
                    hypot(dx - lsx, dy - lsy) <= stickRadius("LSTICK") * 1.32f -> {
                    leftStickPointerId = downId
                    leftStickThumbLocked = (now - lastLeftStickTapMs) <= DOUBLE_TAP_MS
                    lastLeftStickTapMs = if (leftStickThumbLocked) 0L else now
                    markPressed("LSTICK")
                }
                rightStickPointerId == MotionEvent.INVALID_POINTER_ID &&
                    hypot(dx - rsx, dy - rsy) <= stickRadius("RSTICK") * 1.32f -> {
                    rightStickPointerId = downId
                    rightStickThumbLocked = (now - lastRightStickTapMs) <= DOUBLE_TAP_MS
                    lastRightStickTapMs = if (rightStickThumbLocked) 0L else now
                    markPressed("RSTICK")
                }
                dpadPointerId == MotionEvent.INVALID_POINTER_ID &&
                    hypot(dx - dpx, dy - dpy) <= dpadRadius("DPAD") * 1.28f -> {
                    dpadPointerId = downId
                    markPressed("DPAD")
                }
                hypot(dx - gx, dy - gy) <= systemRadius("GUIDE") * 1.35f -> {
                    buttonPointers[downId] = "GUIDE"
                    markPressed("GUIDE")
                    onGuide()
                }
                else -> {
                    buttonAt(dx, dy)?.let { btn ->
                        buttonPointers[downId] = btn
                        markPressed(btn)
                    }
                }
            }
        }

        held.clear()
        var leftActive = false
        var rightActive = false
        var dpadActive = false

        val (lsx, lsy) = centre("LSTICK")
        val (rsx, rsy) = centre("RSTICK")
        val (dpx, dpy) = centre("DPAD")
        val lsTravel = stickRadius("LSTICK") * 0.64f
        val rsTravel = stickRadius("RSTICK") * 0.64f
        val dpRad = dpadRadius("DPAD")

        for (i in 0 until event.pointerCount) {
            if (i == liftedIndex) continue
            val pid = event.getPointerId(i)
            val x = event.getX(i)
            val y = event.getY(i)

            when (pid) {
                leftStickPointerId -> {
                    leftActive = true
                    val (ax, ay) = TouchPad.computeStickAxes(x - lsx, y - lsy, lsTravel, deadzone)
                    leftStickX = ax
                    leftStickY = ay
                }
                rightStickPointerId -> {
                    rightActive = true
                    val (ax, ay) = TouchPad.computeStickAxes(x - rsx, y - rsy, rsTravel, deadzone)
                    rightStickX = ax
                    rightStickY = ay
                }
                dpadPointerId -> {
                    dpadActive = true
                    held.addAll(TouchPad.computeDpadDirections(x - dpx, y - dpy, dpRad))
                }
                else -> {
                    buttonPointers[pid]?.let { lockedBtn ->
                        held.add(lockedBtn)
                    }
                }
            }
        }

        if (!leftActive) {
            leftStickPointerId = MotionEvent.INVALID_POINTER_ID
            leftStickThumbLocked = false
            leftStickX = 0f
            leftStickY = 0f
        }
        if (!rightActive) {
            rightStickPointerId = MotionEvent.INVALID_POINTER_ID
            rightStickThumbLocked = false
            rightStickX = 0f
            rightStickY = 0f
        }
        if (!dpadActive) {
            dpadPointerId = MotionEvent.INVALID_POINTER_ID
        }

        held.forEach { markPressed(it) }
        if (leftActive) markPressed("LSTICK")
        if (rightActive) markPressed("RSTICK")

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
                leftThumb = held.contains("L3") || leftStickThumbLocked,
                rightThumb = held.contains("R3") || rightStickThumbLocked,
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

    // --------------------------------------------------------- Layout Editor

    private fun handleEditorTouch(event: MotionEvent): Boolean {
        val bandHeight = padHeight * 0.10f
        val x = event.x
        val y = event.y

        if (y <= bandHeight) {
            if (event.actionMasked != MotionEvent.ACTION_DOWN) return true
            if (x in padWidth * 0.60f..padWidth * 0.73f) {
                onEdited(elements)
                onDone()
                return true
            }
            if (x in padWidth * 0.02f..padWidth * 0.14f) {
                elements.clear()
                elements.putAll(TouchPad.initial())
                selected = null
                invalidate()
                return true
            }
            if (selected != null && x in padWidth * 0.76f..padWidth * 0.88f) {
                resizeSelected(-0.1f)
                return true
            }
            if (selected != null && x in padWidth * 0.885f..padWidth * 0.985f) {
                resizeSelected(0.1f)
                return true
            }
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                selected = elementAt(x, y)
                dragging = selected
                lastDragX = x
                lastDragY = y
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val id = dragging
                if (id != null) {
                    val e = elements[id] ?: return true
                    val dx = (x - lastDragX) / padWidth
                    val dy = (y - lastDragY) / padHeight
                    val moved = e.copy(
                        x = (e.x + dx).coerceIn(0.02f, 0.98f),
                        y = (e.y + dy).coerceIn(0.02f, 0.98f),
                    )
                    elements[id] = if (snapToEdges) snapToEdge(moved) else moved
                    lastDragX = x
                    lastDragY = y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = null
                invalidate()
            }
            else -> Unit
        }
        return true
    }

    private fun snapToEdge(element: PadElement): PadElement {
        val marginX = (footprintX(element) / padWidth).coerceIn(0.02f, 0.2f)
        val marginY = (footprintY(element) / padHeight).coerceIn(0.02f, 0.2f)
        val threshold = 0.045f
        fun snap(value: Float, margin: Float): Float = when {
            value - margin <= threshold -> margin
            (1f - margin) - value <= threshold -> 1f - margin
            else -> value
        }
        return element.copy(
            x = snap(element.x, marginX).coerceIn(marginX, 1f - marginX),
            y = snap(element.y, marginY).coerceIn(marginY, 1f - marginY),
        )
    }

    private fun footprintX(element: PadElement): Float = when (element.id) {
        "LSTICK", "RSTICK" -> stickRadius(element.id)
        "DPAD" -> dpadRadius(element.id)
        "ABXY" -> unit() * 0.16f * element.size
        "VIEW", "GUIDE", "MENU", "L3", "R3" -> systemRadius(element.id)
        else -> triggerRect(element.id).width() * 0.5f
    }

    private fun footprintY(element: PadElement): Float = when (element.id) {
        "LSTICK", "RSTICK" -> stickRadius(element.id)
        "DPAD" -> dpadRadius(element.id)
        "ABXY" -> unit() * 0.16f * element.size
        "VIEW", "GUIDE", "MENU", "L3", "R3" -> systemRadius(element.id)
        else -> triggerRect(element.id).height() * 0.5f
    }

    private fun resizeSelected(delta: Float) {
        val id = selected ?: return
        val e = elements[id] ?: return
        elements[id] = e.copy(size = (e.size + delta).coerceIn(0.4f, 2.5f))
        invalidate()
    }

    private fun elementAt(x: Float, y: Float): String? {
        held.clear()
        return TouchPad.ids.firstOrNull { id -> hits(id, x, y) }
    }

    private fun buttonAt(x: Float, y: Float): String? {
        if (triggerRect("LT").contains(x, y)) return "LT"
        if (triggerRect("LB").contains(x, y)) return "LB"
        if (triggerRect("RT").contains(x, y)) return "RT"
        if (triggerRect("RB").contains(x, y)) return "RB"

        for (id in listOf("L3", "R3", "VIEW", "MENU")) {
            val (cx, cy) = centre(id)
            if (hypot(x - cx, y - cy) <= systemRadius(id) * 1.35f) return id
        }

        val hitRadius = padRadius("ABXY") * 1.18f
        for ((name, pos) in abxyButtons("ABXY")) {
            if (hypot(x - pos.first, y - pos.second) <= hitRadius) return name
        }
        return null
    }

    private fun hits(id: String, x: Float, y: Float): Boolean = when (id) {
        "LSTICK", "RSTICK" -> {
            val (cx, cy) = centre(id)
            hypot(x - cx, y - cy) <= stickRadius(id) * 1.25f
        }
        "DPAD" -> {
            val (cx, cy) = centre(id)
            hypot(x - cx, y - cy) <= dpadRadius(id) * 1.20f
        }
        "ABXY" -> {
            val (cx, cy) = centre(id)
            hypot(x - cx, y - cy) <= unit() * 0.155f * element(id).size
        }
        "VIEW", "GUIDE", "MENU", "L3", "R3" -> {
            val (cx, cy) = centre(id)
            hypot(x - cx, y - cy) <= systemRadius(id) * 1.35f
        }
        else -> triggerRect(id).contains(x, y)
    }

    private fun withAlpha(argb: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(argb), Color.green(argb), Color.blue(argb))

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)

    private companion object {
        const val PRESS_BLOOM_MS = 240L
        const val DOUBLE_TAP_MS = 280L
        val XBOX_GREEN = Color.rgb(0x7B, 0xE3, 0x3A)
        val RUNE_CYAN = Color.rgb(0x3A, 0xD2, 0xE8)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
