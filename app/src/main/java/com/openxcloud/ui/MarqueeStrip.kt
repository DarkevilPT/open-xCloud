package com.openxcloud.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/**
 * A slim strip that walks a line of text across itself, right to left, and keeps going.
 *
 * Android's own marquee scrolls once and then gives up, so the movement here is an animator on the
 * label's offset instead: the text enters from the right edge and restarts as soon as it has left
 * the left one, and the animator stops while the view is off screen.
 */
class MarqueeStrip @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private val label = TextView(context).apply {
        setSingleLine(true)
        textSize = 12.5f
        setTextColor(Skin.color("#9FB0C6"))
        gravity = Gravity.CENTER_VERTICAL
        isHorizontalScrollBarEnabled = false
        // Emoji and odd characters keep their own metrics: no extra font padding, no broken
        // ligatures from the text being stretched into a narrow line.
        includeFontPadding = false
        fontFeatureSettings = "\"liga\" 0, \"kern\" 1"
        // Anything that looks like markup must stay literal text, never be parsed as HTML.
        setTextIsSelectable(false)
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

    private val box = RectF()
    private var animator: ValueAnimator? = null
    private var offset = 0f

    init {
        addView(
            label,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT),
        )
        setWillNotDraw(false)
    }

    fun setText(text: String) {
        // Plain text on purpose: the string carries arrows, ellipses and emoji, and any of them
        // would be eaten if this went through HTML.
        label.text = text
        restart()
    }

    override fun onDraw(canvas: Canvas) {
        val radius = height / 2f
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(box, radius, radius, backgroundPaint)
        canvas.drawRoundRect(box, radius, radius, edgePaint)
        super.onDraw(canvas)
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

    private fun restart() {
        animator?.cancel()
        val textWidth = label.paint.measureText(label.text.toString())
        if (width <= 0 || textWidth <= 0f) {
            label.translationX = 0f
            return
        }
        val travel = width + textWidth
        // A steady pace whatever the string is, and brisk enough to read at a glance.
        val duration = (travel / 320f * 1000f).toLong().coerceIn(5000L, 24000L)
        offset = width.toFloat()
        label.translationX = offset
        animator = ValueAnimator.ofFloat(width.toFloat(), -textWidth).apply {
            this.duration = duration
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                offset = it.animatedValue as Float
                label.translationX = offset
            }
            start()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) restart()
    }

    @Suppress("unused")
    private fun stop() {
        animator?.cancel()
        animator = null
        label.translationX = 0f
    }
}
