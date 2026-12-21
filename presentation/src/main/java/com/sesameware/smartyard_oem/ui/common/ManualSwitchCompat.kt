package com.sesameware.smartyard_oem.ui.common

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.SwitchCompat

class ManualSwitchCompat @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.switchStyle
) : SwitchCompat(context, attrs, defStyleAttr) {

    var autoToggle: Boolean = false

    override fun toggle() {
        if (autoToggle) {
            super.toggle()
        }
    }
}
