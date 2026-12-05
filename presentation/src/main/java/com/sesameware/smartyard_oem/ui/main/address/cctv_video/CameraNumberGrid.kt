package com.sesameware.smartyard_oem.ui.main.address.cctv_video

/** Pixel geometry based only on the measured number carousel, never the display size. */
internal data class CameraNumberGrid(
    val width: Int,
    val height: Int,
    val inset: Int,
    val buttonSize: Int,
    val columns: Int,
    val rows: Int,
    val horizontalGap: Int,
    val verticalGap: Int
) {
    val capacity get() = columns * rows
    fun pageFor(index: Int) = index.coerceAtLeast(0) / capacity
    fun pageCount(count: Int) = if (count <= 0) 0 else (count - 1) / capacity + 1

    companion object {
        fun measure(
            width: Int,
            height: Int,
            buttonSize: Int,
            preferredInset: Int,
            minHorizontalGap: Int,
            minVerticalGap: Int
        ): CameraNumberGrid? {
            // Do not attach an adapter with fake 1px geometry before measurement.
            if (buttonSize <= 0 || width < buttonSize || height < buttonSize) return null
            val inset = preferredInset.coerceIn(0, (width - buttonSize) / 2)
            val availableWidth = width - 2 * inset
            val horizontalGap = minHorizontalGap.coerceAtLeast(0)
            val verticalGap = minVerticalGap.coerceAtLeast(0)
            val columns = 1 + (availableWidth - buttonSize) / (buttonSize + horizontalGap)
            val rows = 1 + (height - buttonSize) / (buttonSize + verticalGap)
            return CameraNumberGrid(
                width, height, inset, buttonSize, columns, rows,
                if (columns > 1) (availableWidth - columns * buttonSize) / (columns - 1) else 0,
                if (rows > 1) (height - rows * buttonSize) / (rows - 1) else 0
            )
        }
    }
}

/** A stale snap must not supersede a button click or a geometry restoration. */
internal class CameraCarouselSelection {
    var pendingTarget: Int? = null
        private set

    fun request(index: Int) { pendingTarget = index }
    fun onUserDrag() { pendingTarget = null }
    fun acceptSnap(index: Int): Boolean {
        val target = pendingTarget
        if (target != null && target != index) return false
        pendingTarget = null
        return true
    }
}
