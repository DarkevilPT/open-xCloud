package com.openxcloud.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
 * Its layout is data ([TouchPad]): in the editor each control is dragged to a new place and sized
 * with the bar, so the same pad can be tuned for one pair of thumbs.
 *
 * It writes [GamepadFrame]s through the same handler as a physical pad, so the input channel cannot
 * tell them apart, and the two sources merge.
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
    private val tint: Int = 0xFF7BE33A.toInt(),
    private val ornate: Boolean = false,
    private val classic: Boolean = false,
    finish: String = "DEFAULT",
    private val idleHideSeconds: Int = 0,
) : View(context) {

    private val scale = scalePercent.coerceIn(20, 140) / 100f
    /** Ink is authored at full strength; the opacity setting is the view's alpha. */
    private val alpha = 255
    private val opacityFraction = opacityPercent.coerceIn(5, 100) / 100f
    private val elements = LinkedHashMap(layout)

    private val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(alpha / 3, 16, 26, 38)
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        color = Color.argb(alpha, Color.red(tint), Color.green(tint), Color.blue(tint))
    }
    /** The soft halo that sits just outside a control, brighter while it is pressed. */
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        color = Color.argb(alpha / 2, Color.red(tint), Color.green(tint), Color.blue(tint))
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
    private val selectedRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        color = Skin.color("#4CC2FF")
    }
    private val active = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(alpha * 2 / 5, Color.red(tint), Color.green(tint), Color.blue(tint))
    }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(alpha * 3 / 4, Color.red(tint), Color.green(tint), Color.blue(tint))
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(alpha, 233, 239, 247)
        textAlign = Paint.Align.CENTER
        textSize = dp(15f)
        isFakeBoldText = true
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Skin.color("#E60B121B")
    }

    private val runeEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.argb(alpha, 0x3A, 0xD2, 0xE8)
    }
    private val runeBrass = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
        color = Color.argb(alpha, 0xC0, 0x8A, 0x5A)
    }
    private val runeStud = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(alpha, 0xC0, 0x8A, 0x5A)
    }
    private val runeDeep = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb((alpha * 0.72f).toInt(), 8, 14, 22)
    }

    private val paints = listOf(
        plate, ring, halo, guide, selectionGlow, selectedRing, active, knob, label, barPaint,
        runeEdge, runeBrass, runeStud, runeDeep,
    )

    /** Plain white or washed-out ink, the way the browser clients offer it. */
    private val finishMode = finish.uppercase()
    private val idleHandler = Handler(Looper.getMainLooper())
    private var hiddenByIdle = false
    private val idleFade = Runnable {
        if (!editing && held.isEmpty() && dragging == null) fadeOut()
    }

    init {
        if (finishMode != "DEFAULT") {
            val matrix = ColorMatrix().apply {
                if (finishMode == "WHITE") {
                    // Grayscale, then brightened so it reads as white rather than grey.
                    setSaturation(0f)
                    postConcat(ColorMatrix(floatArrayOf(
                        1.9f, 0f, 0f, 0f, 40f,
                        0f, 1.9f, 0f, 0f, 40f,
                        0f, 0f, 1.9f, 0f, 40f,
                        0f, 0f, 0f, 1f, 0f,
                    )))
                } else {
                    setSaturation(0.3f)
                }
            }
            val filter = ColorMatrixColorFilter(matrix)
            paints.forEach { it.colorFilter = filter }
        }
    }

    /** Fade the pad away while nothing is being touched, and bring it back on the first touch. */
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

    /** The opacity setting is the ceiling; going idle takes the pad the rest of the way down. */
    private fun applyOpacity() {
        setAlpha(opacityFraction)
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
        super.onDetachedFromWindow()
    }

    private val classicPlate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(150, 24, 28, 36)
    }
    private val classicEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        color = Color.argb(120, 235, 242, 250)
    }
    private val classicInk = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(230, 238, 243, 250)
    }
    private val facePaints = mapOf(
        "A" to Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(235, 84, 178, 74) },
        "B" to Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(235, 226, 74, 63) },
        "X" to Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(235, 42, 132, 214) },
        "Y" to Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(235, 240, 178, 40) },
    )
    private val faceInk = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = dp(14f)
        isFakeBoldText = true
    }

    private var padWidth = 0
    private var padHeight = 0
    private var leftStickX = 0f
    private var leftStickY = 0f
    private var rightStickX = 0f
    private var rightStickY = 0f
    private val held = mutableSetOf<String>()

    /** When each control was pressed, so its halo can bloom and fade. */
    private val pressedAt = HashMap<String, Long>()
    private var dragging: String? = null
    private var lastDragX = 0f
    private var lastDragY = 0f
    private var selected: String? = null

    private fun unit(): Float = minOf(padWidth, padHeight).toFloat() * scale
    private fun element(id: String): PadElement = elements[id] ?: TouchPad.initial()[id]!!
    private fun centre(id: String): Pair<Float, Float> {
        val e = element(id)
        return padWidth * e.x to padHeight * e.y
    }

    private fun pillRect(id: String): RectF {
        val e = element(id)
        val (cx, cy) = centre(id)
        val halfWidth = unit() * 0.062f * e.size
        val halfHeight = unit() * 0.026f * e.size
        return RectF(cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight)
    }

    private fun stickRadius(id: String): Float = unit() * 0.115f * element(id).size
    private fun padRadius(id: String): Float = unit() * 0.040f * element(id).size
    private fun dpadArm(id: String): Float = unit() * 0.062f * element(id).size

    private fun abxyButtons(id: String): Map<String, Pair<Float, Float>> =
        TouchPad.abxyPositions(element(id), padWidth, padHeight, unit())

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        padWidth = width
        padHeight = height
    }

    override fun onDraw(canvas: Canvas) {
        if (editing && gridPercent > 0) drawGuides(canvas)
        drawPill(canvas, pillRect("LT"), "LT", held.contains("LT"), "LT")
        drawPill(canvas, pillRect("LB"), "LB", held.contains("LB"), "LB")
        drawPill(canvas, pillRect("RT"), "RT", held.contains("RT"), "RT")
        drawPill(canvas, pillRect("RB"), "RB", held.contains("RB"), "RB")
        drawPill(canvas, pillRect("L3"), "LS", held.contains("L3"), "L3")
        drawPill(canvas, pillRect("R3"), "RS", held.contains("R3"), "R3")
        drawPill(canvas, pillRect("VIEW"), "", held.contains("VIEW"), "VIEW")
        drawViewGlyph(canvas, pillRect("VIEW"))
        drawPill(canvas, pillRect("MENU"), "", held.contains("MENU"), "MENU")
        drawMenuGlyph(canvas, pillRect("MENU"))

        drawDpad(canvas)
        drawStick(canvas, "LSTICK", leftStickX, leftStickY)
        drawStick(canvas, "RSTICK", rightStickX, rightStickY)

        val abxy = abxyButtons("ABXY")
        listOf("Y", "X", "B", "A").forEach { name ->
            val centre = abxy[name]!!
            drawPad(canvas, centre.first, centre.second, padRadius("ABXY"), name, held.contains(name), "ABXY")
        }

        drawPad(canvas, padWidth * 0.5f, padHeight * 0.048f, unit() * 0.030f, "◉", false, "HIDE")

        if (editing) drawEditorBar(canvas)

        // Keep the frames coming only while something is actually moving: a pulsing selection or
        // a halo still fading out.
        val now = SystemClock.uptimeMillis()
        pressedAt.entries.removeAll { now - it.value > PRESS_BLOOM_MS }
        if (editing || pressedAt.isNotEmpty()) postInvalidateOnAnimation()
    }

    /** Guide lines for placing controls, so a layout can be kept symmetrical by hand. */
    private fun drawGuides(canvas: Canvas) {
        val step = gridPercent / 100f
        var f = step
        while (f < 1f) {
            canvas.drawLine(padWidth * f, 0f, padWidth * f, padHeight.toFloat(), guide)
            canvas.drawLine(0f, padHeight * f, padWidth.toFloat(), padHeight * f, guide)
            f += step
        }
        // The safe edge band every control should stay inside.
        val margin = dp(6f)
        canvas.drawRoundRect(
            RectF(margin, margin, padWidth - margin, padHeight - margin),
            dp(14f),
            dp(14f),
            guide,
        )
    }

    private fun drawEditorBar(canvas: Canvas) {
        val height = padHeight * 0.10f
        canvas.drawRect(0f, 0f, padWidth.toFloat(), height, barPaint)
        val text = Paint(label).apply { textSize = dp(14f) }
        selected?.let { id ->
            canvas.drawText(
                "${id}  ${String.format(java.util.Locale.US, "%.0f", element(id).size * 100)}%",
                padWidth * 0.42f,
                height / 2f - (text.descent() + text.ascent()) / 2f,
                text,
            )
        }
        drawBarButton(canvas, RectF(padWidth * 0.76f, height * 0.18f, padWidth * 0.88f, height * 0.82f), "−")
        drawBarButton(canvas, RectF(padWidth * 0.885f, height * 0.18f, padWidth * 0.985f, height * 0.82f), "＋")
        drawBarButton(canvas, RectF(padWidth * 0.02f, height * 0.18f, padWidth * 0.14f, height * 0.82f), resetLabel)
        drawBarButton(canvas, RectF(padWidth * 0.60f, height * 0.18f, padWidth * 0.73f, height * 0.82f), doneLabel)
        if (selected != null) {
            outline(canvas, selected!!)
        }
    }

    private fun drawBarButton(canvas: Canvas, box: RectF, text: String) {
        canvas.drawRoundRect(box, dp(10f), dp(10f), plate)
        canvas.drawRoundRect(box, dp(10f), dp(10f), ring)
        canvas.drawText(text, box.centerX(), box.centerY() - (label.descent() + label.ascent()) / 2f, label)
    }

    private fun outline(canvas: Canvas, id: String) {
        // A slow breath on the selection keeps the edited control obvious under a thumb.
        val pulse = 0.5f + 0.5f * kotlin.math.sin(SystemClock.uptimeMillis() / 420f)
        selectionGlow.alpha = (70 + 90 * pulse).toInt()
        selectionGlow.strokeWidth = dp(2f + 1.4f * pulse)
        when (id) {
            "LSTICK", "RSTICK" -> {
                val (cx, cy) = centre(id)
                canvas.drawCircle(cx, cy, stickRadius(id) * 1.18f, selectionGlow)
            }
            "ABXY" -> {
                val (cx, cy) = centre(id)
                canvas.drawCircle(cx, cy, unit() * 0.158f * element(id).size, selectionGlow)
            }
            "DPAD" -> {
                val (cx, cy) = centre(id)
                canvas.drawCircle(cx, cy, dpadArm(id) * 1.52f, selectionGlow)
            }
            else -> {
                val box = RectF(pillRect(id))
                box.inset(-dp(3f), -dp(3f))
                canvas.drawRoundRect(box, dp(14f), dp(14f), selectionGlow)
            }
        }
    }

    /**
     * A ring that grows and fades after a press: the same feedback a physical pad gives through
     * the shell, here drawn on the glass.
     */
    private fun drawBloom(canvas: Canvas, id: String, cx: Float, cy: Float, radius: Float) {
        val started = pressedAt[id] ?: return
        val progress = (SystemClock.uptimeMillis() - started) / PRESS_BLOOM_MS.toFloat()
        if (progress >= 1f) return
        val paint = Paint(halo).apply {
            alpha = (alpha * (1f - progress) * 0.85f).toInt().coerceIn(0, 255)
            strokeWidth = dp(1.6f + 2.4f * progress)
        }
        canvas.drawCircle(cx, cy, radius * (1f + 0.28f * progress), paint)
    }

    /**
     * Marks the press for its bloom only. The phone must not buzz for every touch on the glass:
     * rumble belongs to the game, delivered through the session, not to the pad's own corners.
     */
    private fun markPressed(id: String) {
        if (pressedAt[id] == null) pressedAt[id] = SystemClock.uptimeMillis()
    }

    private fun drawPill(canvas: Canvas, box: RectF, text: String, pressed: Boolean, id: String) {
        if (classic) {
            drawClassicPill(canvas, box, text, pressed, id)
            return
        }
        if (ornate) {
            drawRunePill(canvas, box, text, pressed, id)
            return
        }
        drawBloom(canvas, id, box.centerX(), box.centerY(), maxOf(box.width(), box.height()) * 0.62f)
        canvas.drawRoundRect(box, dp(12f), dp(12f), if (pressed) active else plate)
        canvas.drawRoundRect(box, dp(12f), dp(12f), if (editing && selected == id) selectedRing else ring)
        canvas.drawText(text, box.centerX(), box.centerY() - (label.descent() + label.ascent()) / 2f, label)
    }

    private fun drawPad(canvas: Canvas, cx: Float, cy: Float, radius: Float, text: String, pressed: Boolean, id: String) {
        if (classic) {
            drawClassicPad(canvas, cx, cy, radius, text, pressed, id)
            return
        }
        if (ornate) {
            drawRunePad(canvas, cx, cy, radius, text, pressed, id)
            return
        }
        drawBloom(canvas, id, cx, cy, radius)
        canvas.drawCircle(cx, cy, radius, if (pressed) active else plate)
        canvas.drawCircle(cx, cy, radius, ring)
        canvas.drawText(text, cx, cy - (label.descent() + label.ascent()) / 2f, label)
    }

    private fun drawStick(canvas: Canvas, id: String, x: Float, y: Float) {
        val (cx, cy) = centre(id)
        val radius = stickRadius(id)
        if (classic) {
            drawClassicStick(canvas, id, cx, cy, radius, x, y)
            return
        }
        if (ornate) {
            drawRuneStick(canvas, id, cx, cy, radius, x, y)
            return
        }
        drawBloom(canvas, id, cx, cy, radius)
        canvas.drawCircle(cx, cy, radius, plate)
        canvas.drawCircle(cx, cy, radius, if (editing && selected == id) selectedRing else ring)
        canvas.drawCircle(cx + x * radius * 0.55f, cy + y * radius * 0.55f, radius * 0.44f, knob)
    }

    // -------------------------------------------------------------- classic skin

    private fun drawClassicPill(canvas: Canvas, box: RectF, text: String, pressed: Boolean, id: String) {
        drawBloom(canvas, id, box.centerX(), box.centerY(), maxOf(box.width(), box.height()) * 0.62f)
        val radius = box.height() / 2f
        if (pressed) {
            val lit = Paint(classicPlate).apply { color = Color.argb(190, 60, 68, 82) }
            canvas.drawRoundRect(box, radius, radius, lit)
        } else {
            canvas.drawRoundRect(box, radius, radius, classicPlate)
        }
        canvas.drawRoundRect(box, radius, radius, ring)
        if (text.isNotEmpty()) {
            canvas.drawText(text, box.centerX(), box.centerY() - (label.descent() + label.ascent()) / 2f, label)
        }
    }

    private fun drawClassicPad(canvas: Canvas, cx: Float, cy: Float, radius: Float, text: String, pressed: Boolean, id: String) {
        drawBloom(canvas, id, cx, cy, radius)
        val face = facePaints[text]
        if (face != null) {
            // Face buttons keep their colours, the way the console pad reads at a glance.
            canvas.drawCircle(cx, cy, radius * 1.02f, face)
            if (pressed) {
                val lit = Paint(face).apply { alpha = 255 }
                canvas.drawCircle(cx, cy, radius * 1.02f, lit)
            }
            canvas.drawText(text, cx, cy - (faceInk.descent() + faceInk.ascent()) / 2f, faceInk)
            return
        }
        canvas.drawCircle(cx, cy, radius, if (pressed) active else classicPlate)
        canvas.drawCircle(cx, cy, radius, ring)
        canvas.drawText(text, cx, cy - (label.descent() + label.ascent()) / 2f, label)
    }

    private fun drawClassicStick(canvas: Canvas, id: String, cx: Float, cy: Float, radius: Float, x: Float, y: Float) {
        drawBloom(canvas, id, cx, cy, radius)
        canvas.drawCircle(cx, cy, radius, classicPlate)
        canvas.drawCircle(cx, cy, radius, ring)
        val kx = cx + x * radius * 0.45f
        val ky = cy + y * radius * 0.45f
        canvas.drawCircle(kx, ky, radius * 0.44f, classicInk)
        canvas.drawCircle(kx, ky, radius * 0.44f, classicEdge)
    }

    private fun drawClassicDpad(canvas: Canvas) {
        val (cx, cy) = centre("DPAD")
        val arm = dpadArm("DPAD")
        val half = unit() * 0.033f * element("DPAD").size
        val spots = listOf(cx to cy - arm, cx to cy + arm, cx - arm to cy, cx + arm to cy)
        spots.forEach { (x, y) ->
            val box = RectF(x - half, y - half, x + half, y + half)
            canvas.drawRoundRect(box, dp(7f), dp(7f), classicPlate)
            canvas.drawRoundRect(box, dp(7f), dp(7f), ring)
        }
        val glyph = Paint(faceInk).apply { textSize = dp(12f) }
        val arrows = listOf("▲" to (cx to cy - arm), "▼" to (cx to cy + arm), "◀" to (cx - arm to cy), "▶" to (cx + arm to cy))
        arrows.forEach { (mark, at) ->
            canvas.drawText(mark, at.first, at.second - (glyph.descent() + glyph.ascent()) / 2f, glyph)
        }
    }

    // ---------------------------------------------------------------- rune skin

    private fun drawRunePill(canvas: Canvas, box: RectF, text: String, pressed: Boolean, id: String) {
        drawBloom(canvas, id, box.centerX(), box.centerY(), maxOf(box.width(), box.height()) * 0.62f)
        val radius = box.height() / 2f
        canvas.drawRoundRect(box, radius, radius, if (pressed) active else runeDeep)
        canvas.drawRoundRect(box, radius, radius, runeEdge)
        val inner = RectF(box).apply { inset(dp(3f), dp(3f)) }
        canvas.drawRoundRect(inner, radius, radius, runeBrass)
        // End studs, the little rivets either side of a shoulder button.
        canvas.drawCircle(box.left + radius * 0.55f, box.centerY(), dp(1.6f), runeStud)
        canvas.drawCircle(box.right - radius * 0.55f, box.centerY(), dp(1.6f), runeStud)
        if (text.isNotEmpty()) {
            canvas.drawText(text, box.centerX(), box.centerY() - (label.descent() + label.ascent()) / 2f, label)
        }
    }

    private fun drawRunePad(canvas: Canvas, cx: Float, cy: Float, radius: Float, text: String, pressed: Boolean, id: String) {
        drawBloom(canvas, id, cx, cy, radius)
        canvas.drawCircle(cx, cy, radius, if (pressed) active else runeDeep)
        canvas.drawCircle(cx, cy, radius, runeEdge)
        canvas.drawCircle(cx, cy, radius * 0.86f, runeBrass)
        // Four points, one per compass direction, with a rivet between each pair.
        val tip = radius * 1.16f
        val half = radius * 0.16f
        for (i in 0 until 4) {
            val angle = Math.PI / 2 * i
            val px = cx + (tip * Math.cos(angle)).toFloat()
            val py = cy + (tip * Math.sin(angle)).toFloat()
            val left = angle + Math.PI / 2
            val path = android.graphics.Path()
            path.moveTo(px, py)
            path.lineTo(
                (px + half * Math.cos(left)).toFloat(),
                (py + half * Math.sin(left)).toFloat(),
            )
            path.lineTo(
                (px - half * Math.cos(left)).toFloat(),
                (py - half * Math.sin(left)).toFloat(),
            )
            path.close()
            canvas.drawPath(path, runeStud)
        }
        for (i in 0 until 4) {
            val angle = Math.PI / 4 + Math.PI / 2 * i
            canvas.drawCircle(
                cx + (radius * 1.02f * Math.cos(angle)).toFloat(),
                cy + (radius * 1.02f * Math.sin(angle)).toFloat(),
                dp(1.7f),
                runeStud,
            )
        }
        if (text.isNotEmpty()) {
            canvas.drawText(text, cx, cy - (label.descent() + label.ascent()) / 2f, label)
        }
    }

    private fun drawRuneStick(canvas: Canvas, id: String, cx: Float, cy: Float, radius: Float, x: Float, y: Float) {
        drawBloom(canvas, id, cx, cy, radius)
        canvas.drawCircle(cx, cy, radius, runeDeep)
        canvas.drawCircle(cx, cy, radius, runeEdge)
        canvas.drawCircle(cx, cy, radius * 0.93f, runeBrass)
        canvas.drawCircle(cx, cy, radius * 0.84f, runeEdge)
        // Tick marks around the well, one every 30 degrees.
        for (i in 0 until 12) {
            val angle = Math.PI / 6 * i
            val inner = radius * 0.70f
            val outer = radius * 0.80f
            canvas.drawLine(
                cx + (inner * Math.cos(angle)).toFloat(),
                cy + (inner * Math.sin(angle)).toFloat(),
                cx + (outer * Math.cos(angle)).toFloat(),
                cy + (outer * Math.sin(angle)).toFloat(),
                runeBrass,
            )
        }
        val knobRadius = radius * 0.44f
        val kx = cx + x * radius * 0.45f
        val ky = cy + y * radius * 0.45f
        canvas.drawCircle(kx, ky, knobRadius, runeDeep)
        canvas.drawCircle(kx, ky, knobRadius, runeEdge)
        canvas.drawCircle(kx, ky, knobRadius * 0.72f, runeBrass)
    }

    private fun drawViewGlyph(canvas: Canvas, box: RectF) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(alpha, 233, 239, 247)
        }
        val w = box.width() * 0.28f
        val h = box.height() * 0.42f
        canvas.drawRect(box.centerX() - w, box.centerY() - h * 0.7f, box.centerX(), box.centerY() + h * 0.3f, paint)
        canvas.drawRect(box.centerX(), box.centerY() - h * 0.3f, box.centerX() + w, box.centerY() + h * 0.7f, paint)
    }

    private fun drawMenuGlyph(canvas: Canvas, box: RectF) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(alpha, 233, 239, 247)
        }
        val w = box.width() * 0.46f
        val gap = box.height() * 0.16f
        var y = box.centerY() - gap
        repeat(3) {
            canvas.drawRect(box.centerX() - w / 2f, y, box.centerX() + w / 2f, y + gap * 0.45f, paint)
            y += gap
        }
    }

    private fun drawDpad(canvas: Canvas) {
        if (classic) {
            drawClassicDpad(canvas)
            return
        }
        val (cx, cy) = centre("DPAD")
        val arm = dpadArm("DPAD")
        val r = unit() * 0.030f * element("DPAD").size
        drawPad(canvas, cx, cy - arm, r, "▲", held.contains("UP"), "DPAD")
        drawPad(canvas, cx, cy + arm, r, "▼", held.contains("DOWN"), "DPAD")
        drawPad(canvas, cx - arm, cy, r, "◀", held.contains("LEFT"), "DPAD")
        drawPad(canvas, cx + arm, cy, r, "▶", held.contains("RIGHT"), "DPAD")
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Unit
            else -> return false
        }

        if (editing) return handleEditorTouch(event)

        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // The first touch on a faded pad only brings it back, so the game never sees a tap
            // meant for a control that was invisible at the time.
            if (revealIfHidden()) {
                scheduleIdleHide()
                return true
            }
        }
        scheduleIdleHide()

        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            hypot(event.x - padWidth * 0.5f, event.y - padHeight * 0.048f) <= unit() * 0.05f
        ) {
            onHide()
            return true
        }

        // A lifted finger is a release, not a press at the place it left: recomputing the
        // buttons from an ACTION_UP position kept every tapped button held down for good.
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            held.clear()
            leftStickX = 0f
            leftStickY = 0f
            rightStickX = 0f
            rightStickY = 0f
            onFrame(GamepadFrame())
            invalidate()
            return true
        }

        val liftedPointer = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            event.actionIndex
        } else {
            -1
        }
        held.clear()
        var leftHeld = false
        var rightHeld = false

        for (i in 0 until event.pointerCount) {
            if (i == liftedPointer) continue
            val x = event.getX(i)
            val y = event.getY(i)
            val (lsx, lsy) = centre("LSTICK")
            val (rsx, rsy) = centre("RSTICK")
            if (!leftHeld && hypot(x - lsx, y - lsy) <= stickRadius("LSTICK") * 1.3f) {
                leftHeld = true
                leftStickX = ((x - lsx) / (stickRadius("LSTICK") * 0.6f)).coerceIn(-1f, 1f)
                leftStickY = ((y - lsy) / (stickRadius("LSTICK") * 0.6f)).coerceIn(-1f, 1f)
                continue
            }
            if (!rightHeld && hypot(x - rsx, y - rsy) <= stickRadius("RSTICK") * 1.3f) {
                rightHeld = true
                rightStickX = ((x - rsx) / (stickRadius("RSTICK") * 0.6f)).coerceIn(-1f, 1f)
                rightStickY = ((y - rsy) / (stickRadius("RSTICK") * 0.6f)).coerceIn(-1f, 1f)
                continue
            }
            buttonAt(x, y)?.let { held.add(it) }
        }

        held.forEach { markPressed(it) }
        if (leftHeld) markPressed("LSTICK")
        if (rightHeld) markPressed("RSTICK")

        if (!leftHeld) {
            leftStickX = 0f
            leftStickY = 0f
        }
        if (!rightHeld) {
            rightStickX = 0f
            rightStickY = 0f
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

    private fun handleEditorTouch(event: MotionEvent): Boolean {
        val bandHeight = padHeight * 0.10f
        val x = event.x
        val y = event.y

        if (y <= bandHeight) {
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

    /**
     * Pulls a control onto the closest border when it is dragged near one, and keeps its own
     * footprint inside that border, so a big trigger can still sit flush against the edge without
     * half of it falling off the screen.
     */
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
        "LSTICK", "RSTICK" -> unit() * 0.115f * element.size
        "ABXY", "DPAD" -> unit() * 0.17f * element.size
        else -> unit() * 0.062f * element.size
    }

    private fun footprintY(element: PadElement): Float = when (element.id) {
        "LSTICK", "RSTICK" -> unit() * 0.115f * element.size
        "ABXY", "DPAD" -> unit() * 0.17f * element.size
        else -> unit() * 0.026f * element.size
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
        if (pillRect("LT").contains(x, y)) return "LT"
        if (pillRect("LB").contains(x, y)) return "LB"
        if (pillRect("RT").contains(x, y)) return "RT"
        if (pillRect("RB").contains(x, y)) return "RB"
        if (pillRect("L3").contains(x, y)) return "L3"
        if (pillRect("R3").contains(x, y)) return "R3"
        if (pillRect("VIEW").contains(x, y)) return "VIEW"
        if (pillRect("MENU").contains(x, y)) return "MENU"

        val (dcx, dcy) = centre("DPAD")
        val arm = dpadArm("DPAD")
        val hit = unit() * 0.05f * element("DPAD").size
        if (hypot(x - dcx, y - (dcy - arm)) <= hit) return "UP"
        if (hypot(x - dcx, y - (dcy + arm)) <= hit) return "DOWN"
        if (hypot(x - (dcx - arm), y - dcy) <= hit) return "LEFT"
        if (hypot(x - (dcx + arm), y - dcy) <= hit) return "RIGHT"

        val radius = unit() * 0.050f * element("ABXY").size
        for ((name, centre) in abxyButtons("ABXY")) {
            if (hypot(x - centre.first, y - centre.second) <= radius) return name
        }
        return null
    }

    private fun hits(id: String, x: Float, y: Float): Boolean = when (id) {
        "LSTICK" -> {
            val (cx, cy) = centre(id)
            hypot(x - cx, y - cy) <= stickRadius(id) * 1.3f
        }
        "RSTICK" -> {
            val (cx, cy) = centre(id)
            hypot(x - cx, y - cy) <= stickRadius(id) * 1.3f
        }
        "DPAD" -> {
            val (cx, cy) = centre(id)
            hypot(x - cx, y - cy) <= dpadArm(id) * 1.8f
        }
        "ABXY" -> {
            val (cx, cy) = centre(id)
            hypot(x - cx, y - cy) <= unit() * 0.155f * element(id).size
        }
        else -> pillRect(id).contains(x, y)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private companion object {
        const val PRESS_BLOOM_MS = 260L
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
