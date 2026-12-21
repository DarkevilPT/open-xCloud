package com.openxcloud.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

/**
 * A slim strip that walks a line of text across itself, right to left, and keeps going.
 *
 * The line is drawn straight onto the canvas rather than laid out as a child view: that is the only
 * way the text is centred on the strip's own middle line exactly, whatever the emoji and odd glyphs
 * in it do to a view's measured height. Android's own marquee also stops after one pass, so the
 * offset is animated here and restarts when the text leaves the left edge.
 */
class MarqueeStrip @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.color("#9FB0C6")
        textSize = 12.5f * resources.displayMetrics.scaledDensity
        typeface = Typeface.DEFAULT
        // No letter stretching: emoji and ligatures keep their own shapes.
    }

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Skin.color("#0D141D")
    }

    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
        color = Skin.color("#1B2431")
    }

    /** Told which line is on show, so the caller can react to an update line being reached. */
    var onLineChanged: ((String) -> Unit)? = null

    private val box = RectF()
    private val clipPath = Path()
    private var animator: ValueAnimator? = null
    private var text = ""
    private var lines: List<String> = emptyList()
    private var lineIndex = 0
    private var offsetX = 0f

    fun setText(value: String) {
        // Plain text on purpose: the string carries arrows, ellipses and emoji, and any of them
        // would be eaten if this went through markup.
        lines = listOf(value)
        lineIndex = 0
        text = value
        restart()
    }

    /** Several lines take turns, one per pass: the standing message, then an update, and so on. */
    fun setLines(values: List<String>) {
        lines = values.filter { it.isNotBlank() }.ifEmpty { listOf("") }
        lineIndex = 0
        text = lines.first()
        restart()
    }

    fun setTextColor(color: Int) {
        textPaint.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val half = edgePaint.strokeWidth / 2f
        box.set(half, half, width - half, height - half)
        val radius = box.height() / 2f
        canvas.drawRoundRect(box, radius, radius, backgroundPaint)
        canvas.drawRoundRect(box, radius, radius, edgePaint)
        if (text.isEmpty()) return

        // Centre on the font's own metrics and clip to the rounded pill contour.
        val baseline = height / 2f - (textPaint.ascent() + textPaint.descent()) / 2f
        clipPath.reset()
        clipPath.addRoundRect(box, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawText(text, offsetX, baseline, textPaint)
        canvas.restore()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restart()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        restart()
    }

    /** Moves to the next line, if the strip was given more than one. */
    private fun advance() {
        if (lines.size <= 1) return
        lineIndex = (lineIndex + 1) % lines.size
        text = lines[lineIndex]
        onLineChanged?.invoke(text)
        // Restarting from inside the animator's own repeat callback would cancel the animation
        // that is currently running; the next frame is soon enough.
        post { restart() }
    }

    private fun restart() {
        animator?.cancel()
        animator = null
        val textWidth = textPaint.measureText(text)
        if (width <= 0 || textWidth <= 0f) {
            offsetX = 0f
            invalidate()
            return
        }
        offsetX = width.toFloat()
        invalidate()
        animator = ValueAnimator.ofFloat(width.toFloat(), -textWidth).apply {
            duration = ((width + textWidth) / 170f * 1000f).toLong().coerceIn(8000L, 40000L)
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                offsetX = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationRepeat(animation: android.animation.Animator) {
                    advance()
                }
            })
            start()
        }
    }
}
