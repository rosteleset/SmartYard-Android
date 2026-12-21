package com.sesameware.smartyard_oem.ui.common

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.withStyledAttributes
import com.sesameware.smartyard_oem.R

class MaxScaleTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    init {
        context.withStyledAttributes(attrs, R.styleable.MaxScaleTextView, defStyleAttr, 0) {
            val maxFontScale = getFloat(R.styleable.MaxScaleTextView_maxFontScale, -1f)
            val currentScale = resources.configuration.fontScale

            if (maxFontScale > 0f && currentScale > maxFontScale) {
                val unscaledSizePx = textSize / currentScale
                setTextSize(TypedValue.COMPLEX_UNIT_PX, unscaledSizePx * maxFontScale)
            }
        }
    }
}
