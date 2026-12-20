package com.openxcloud.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView

/**
 * A slim strip that walks a line of text across itself, right to left, and keeps going.
 *
 * Android's own marquee scrolls once and then gives up, so the movement here is an animator on the
 * label's offset instead: the text enters from the right edge and restarts as soon as it has left
 * the left one, and the animator stops while the view is off screen.
 *
 * The label is measured without a width limit on purpose. Left inside a FrameLayout it would be
 * measured at most as wide as the strip and the end of a long line would never be drawn at all.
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
        // ligatures from the text being squeezed into a narrow line.
        includeFontPadding = false
        fontFeatureSettings = "\"liga\" 0, \"kern\" 1"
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

    init {
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        setWillNotDraw(false)
        clipChildren = true
    }

    fun setText(text: String) {
        // Plain text on purpose: the string carries arrows, ellipses and emoji, and any of them
        // would be eaten if this went through HTML.
        label.text = text
        requestLayout()
        restart()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        label.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val desiredHeight = label.measuredHeight + paddingTop + paddingBottom
        setMeasuredDimension(width, resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // Full height so the label's own centred gravity puts the line in the middle of the strip.
        label.layout(0, 0, label.measuredWidth, height)
        if (changed) restart()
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

    private fun restart() {
        animator?.cancel()
        animator = null
        val textWidth = label.measuredWidth.takeIf { it > 0 }?.toFloat()
            ?: label.paint.measureText(label.text.toString())
        if (width <= 0 || textWidth <= 0f) {
            label.translationX = 0f
            return
        }
        label.translationX = width.toFloat()
        animator = ValueAnimator.ofFloat(width.toFloat(), -textWidth).apply {
            duration = travelMillis(width + textWidth).toLong().coerceIn(5000L, 26000L)
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { label.translationX = it.animatedValue as Float }
            start()
        }
    }

    /** A steady pace whatever the string is, a touch slower than a crawl and quick enough to read. */
    private fun travelMillis(distance: Float): Float = distance / 260f * 1000f

    @Suppress("unused")
    private fun stop() {
        animator?.cancel()
        animator = null
        label.translationX = 0f
    }
}
