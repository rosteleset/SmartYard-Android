package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.graphics.Rect
import android.view.View
import androidx.annotation.Px
import androidx.recyclerview.widget.RecyclerView
import timber.log.Timber

class SliderDecoration(@Px private val innerSpacing: Int) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(
        outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State
    ) {
        val itemPosition = parent.getChildAdapterPosition(view)
        if (itemPosition == RecyclerView.NO_POSITION) return

        val halfInnerSpacing = innerSpacing / 2

        val viewWidth = if (view.width > 0) view.width else view.measuredWidth

        if (viewWidth <= 0) {
            Timber.v("getItemOffsets: position=$itemPosition, viewWidth not ready")
            outRect.left = halfInnerSpacing
            outRect.right = halfInnerSpacing
            view.post { parent.invalidateItemDecorations() }
            return
        }

        val parentWidth = parent.width
        val outerSpacing = (parentWidth - viewWidth) / 2
        Timber.v("getItemOffsets: position=$itemPosition, viewWidth=$viewWidth, outerSpacing=$outerSpacing")

        outRect.left = if (itemPosition == 0) outerSpacing else halfInnerSpacing

        outRect.right = if (itemPosition == state.itemCount - 1) outerSpacing else halfInnerSpacing
    }
}