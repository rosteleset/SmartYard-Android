package com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import kotlin.math.min

/**
 * Maps pixels of the processed frame to a view of the given size: the frame is fitted
 * into the view keeping its aspect ratio and centred. The frame image and all polygons
 * are drawn through the same transform, so they always match.
 */
class FrameTransform(
    frameWidth: Int,
    frameHeight: Int,
    viewSize: Size
) {
    val scale: Float = min(viewSize.width / frameWidth, viewSize.height / frameHeight)
    val frameSize: Size = Size(frameWidth * scale, frameHeight * scale)
    val frameOffset: Offset = Offset(
        (viewSize.width - frameSize.width) / 2,
        (viewSize.height - frameSize.height) / 2
    )

    fun toView(x: Float, y: Float): Offset =
        Offset(frameOffset.x + x * scale, frameOffset.y + y * scale)
}

const val MIN_ZOOM = 1f
const val MAX_ZOOM = 5f
const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * Zoom of a view scaled around its centre and then translated by [offset].
 * The offset is kept so that the zoomed content always covers the view.
 */
data class ZoomState(val scale: Float = MIN_ZOOM, val offset: Offset = Offset.Zero) {

    // Zoom by [zoom] around [centroid] (relative to the view centre), then move by [pan]
    fun transform(centroid: Offset, pan: Offset, zoom: Float, viewSize: Size): ZoomState {
        // The release event has no pressed pointers, so its centroid is unspecified (NaN)
        if (!centroid.isSpecified) return this
        val newScale = (scale * zoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val newOffset = centroid - (centroid - offset) * (newScale / scale) + pan
        return ZoomState(newScale, clampOffset(newOffset, newScale, viewSize))
    }

    // Double tap: back to 1x when zoomed, otherwise zoom in around the tap point
    fun toggle(tap: Offset, viewSize: Size): ZoomState =
        if (scale > MIN_ZOOM) ZoomState()
        else ZoomState().transform(tap, Offset.Zero, DOUBLE_TAP_ZOOM, viewSize)

    companion object {
        fun clampOffset(offset: Offset, scale: Float, viewSize: Size): Offset {
            val maxX = (scale - 1) * viewSize.width / 2
            val maxY = (scale - 1) * viewSize.height / 2
            return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
        }
    }
}
