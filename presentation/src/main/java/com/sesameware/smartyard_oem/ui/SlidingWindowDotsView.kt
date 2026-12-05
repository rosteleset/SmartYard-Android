package com.sesameware.smartyard_oem.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.sesameware.smartyard_oem.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A pager-driven, seven-dot window. Feed [onPageScrolled] from either pager implementation
 * and use [setSelected] for immediate initialization/jumps (including recycled rows).
 * Owns no pager, callbacks, animators or delayed work; swipe frames are its only animation clock.
 */
class SlidingWindowDotsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotRadius: Float
    private val dotGap: Float
    private val selectedColor: Int
    private val unselectedColor: Int
    private val unselectedScale: Float
    private val unselectedAlpha: Float
    private var pagePosition = 0.0

    var count: Int = 0
        set(value) {
            val newCount = value.coerceAtLeast(0)
            if (field == newCount) return
            field = newCount
            pagePosition = pagePosition.coerceIn(0.0, max(0, newCount - 1).toDouble())
            requestLayout()
            invalidate()
        }

    var selection: Int
        get() = pagePosition.toInt()
        set(value) = setSelected(value)

    init {
        val density = resources.displayMetrics.density
        val attributes = context.obtainStyledAttributes(attrs, R.styleable.SlidingWindowDotsView, defStyleAttr, 0)
        try {
            dotRadius = attributes.getDimension(R.styleable.SlidingWindowDotsView_dotsRadius, 6f * density).coerceAtLeast(0f)
            dotGap = attributes.getDimension(R.styleable.SlidingWindowDotsView_dotsGap, 8f * density).coerceAtLeast(0f)
            selectedColor = attributes.getColor(R.styleable.SlidingWindowDotsView_dotsSelectedColor, Color.WHITE)
            unselectedColor = attributes.getColor(R.styleable.SlidingWindowDotsView_dotsUnselectedColor, Color.LTGRAY)
            unselectedScale = attributes.getFloat(R.styleable.SlidingWindowDotsView_dotsUnselectedScale, 0.9f).coerceIn(0f, 1f)
            unselectedAlpha = attributes.getFloat(R.styleable.SlidingWindowDotsView_dotsUnselectedAlpha, 0.75f).coerceIn(0f, 1f)
        } finally {
            attributes.recycle()
        }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Immediately resets all visual progress; deliberately never animates a recycled row. */
    fun setSelected(position: Int) {
        updatePosition(position.toDouble())
    }

    fun onPageScrolled(position: Int, positionOffset: Float) {
        if (!positionOffset.isFinite()) return
        updatePosition(position.toDouble() + positionOffset.coerceIn(0f, 1f))
    }

    private fun updatePosition(position: Double) {
        val bounded = position.coerceIn(0.0, max(0, count - 1).toDouble())
        if (pagePosition == bounded) return
        pagePosition = bounded
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val visible = min(count, MAX_DOTS)
        val contentWidth = if (visible == 0) 0f else (2f * dotRadius) + ((visible - 1) * ((2f * dotRadius) + dotGap))
        val contentHeight = if (visible == 0) 0f else 2f * dotRadius
        setMeasuredDimension(
            resolveSize(max(suggestedMinimumWidth, ceil(contentWidth).toInt() + paddingLeft + paddingRight), widthMeasureSpec),
            resolveSize(max(suggestedMinimumHeight, ceil(contentHeight).toInt() + paddingTop + paddingBottom), heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val visible = min(count, MAX_DOTS)
        if (visible == 0 || dotRadius <= 0f) return
        val availableWidth = (width - paddingLeft - paddingRight).coerceAtLeast(0).toFloat()
        val availableHeight = (height - paddingTop - paddingBottom).coerceAtLeast(0).toFloat()
        val pitch = 2f * dotRadius + dotGap
        val naturalWidth = 2f * dotRadius + (visible - 1) * pitch
        val scale = min(1f, min(availableWidth / naturalWidth, availableHeight / (2f * dotRadius)))
        if (scale <= 0f) return
        val left = paddingLeft + (availableWidth - naturalWidth * scale) / 2f
        val centerY = paddingTop + availableHeight / 2f
        val maxStart = max(0, count - visible)
        val windowStart = (pagePosition - visible / 2).coerceIn(0.0, maxStart.toDouble())
        val first = floor(windowStart).toInt()
        val fraction = (windowStart - first).toFloat()
        val leftContinuation = min(1.0, windowStart).toFloat()
        val rightContinuation = min(1.0, maxStart - windowStart).toFloat()

        // Six circles translate normally. The seventh fades out at the departing edge,
        // then reappears at the arriving edge, with the identity swap at zero opacity.
        // This avoids drawing an eighth circle even during fractional window movement.
        for (slot in 0 until visible) {
            val page: Int
            val coordinate: Float
            val visibility: Float
            if (slot == 0 && fraction > 0f) {
                if (fraction < 0.5f) {
                    page = first
                    coordinate = 0f
                    visibility = 1f - 2f * fraction
                } else {
                    page = first + visible
                    coordinate = (visible - 1).toFloat()
                    visibility = 2f * fraction - 1f
                }
            } else {
                page = first + slot
                coordinate = slot - fraction
                visibility = 1f
            }
            val selected = (1.0 - abs(page - pagePosition)).coerceIn(0.0, 1.0).toFloat()
            val edgeScale = 1f - 0.5f * max(
                leftContinuation * (1f - coordinate / 2f).coerceIn(0f, 1f),
                rightContinuation * (1f - (visible - 1 - coordinate) / 2f).coerceIn(0f, 1f)
            )
            // A selected dot is always full-size/full-color, including at either end.
            val emphasis = edgeScale + (1f - edgeScale) * selected
            val radius = dotRadius * scale * (unselectedScale + (1f - unselectedScale) * selected) * emphasis * visibility
            val color = ColorUtils.blendARGB(unselectedColor, selectedColor, selected)
            paint.color = color
            paint.alpha = (Color.alpha(color) * (unselectedAlpha + (1f - unselectedAlpha) * selected) * emphasis * visibility).toInt()
            val logicalX = (dotRadius + coordinate * pitch) * scale
            val centerX = if (layoutDirection == LAYOUT_DIRECTION_RTL) left + naturalWidth * scale - logicalX else left + logicalX
            if (radius > 0f) canvas.drawCircle(centerX, centerY, radius, paint)
        }
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        invalidate()
    }

    private companion object {
        const val MAX_DOTS = 7
    }
}
