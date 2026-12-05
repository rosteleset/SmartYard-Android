package com.sesameware.smartyard_oem

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking.FrameTransform
import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking.MAX_ZOOM
import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking.MIN_ZOOM
import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking.ZoomState
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameTransformTest {
    private fun assertOffset(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, 0.01f)
        assertEquals(expected.y, actual.y, 0.01f)
    }

    @Test fun frameOfViewAspectFillsView() {
        val transform = FrameTransform(1920, 1080, Size(960f, 540f))
        assertOffset(Offset(0f, 0f), transform.toView(0f, 0f))
        assertOffset(Offset(960f, 540f), transform.toView(1920f, 1080f))
        assertOffset(Offset(480f, 270f), transform.toView(960f, 540f))
    }

    @Test fun frameWiderThanViewIsCentredVertically() {
        val transform = FrameTransform(1920, 1080, Size(960f, 1000f))
        assertOffset(Offset(0f, 230f), transform.toView(0f, 0f))
        assertOffset(Offset(960f, 770f), transform.toView(1920f, 1080f))
        assertOffset(Offset(480f, 500f), transform.toView(960f, 540f))
    }

    @Test fun frameNarrowerThanViewIsCentredHorizontally() {
        val transform = FrameTransform(1080, 1920, Size(1000f, 960f))
        assertOffset(Offset(230f, 0f), transform.toView(0f, 0f))
        assertOffset(Offset(770f, 960f), transform.toView(1080f, 1920f))
        assertOffset(Offset(500f, 480f), transform.toView(540f, 960f))
    }

    @Test fun zoomStaysWithinLimits() {
        val view = Size(1000f, 500f)
        assertEquals(MAX_ZOOM, ZoomState().transform(Offset.Zero, Offset.Zero, 100f, view).scale)
        assertEquals(MIN_ZOOM, ZoomState().transform(Offset.Zero, Offset.Zero, 0.1f, view).scale)
    }

    @Test fun panCannotLeaveFrame() {
        val view = Size(1000f, 500f)
        val zoomed = ZoomState(scale = 2f).transform(Offset.Zero, Offset(10_000f, -10_000f), 1f, view)
        assertOffset(Offset(500f, -250f), zoomed.offset)
        val notZoomed = ZoomState().transform(Offset.Zero, Offset(100f, 100f), 1f, view)
        assertOffset(Offset.Zero, notZoomed.offset)
    }

    @Test fun doubleTapTogglesZoom() {
        val view = Size(1000f, 500f)
        val zoomed = ZoomState().toggle(Offset.Zero, view)
        assertEquals(2.5f, zoomed.scale)
        assertEquals(ZoomState(), zoomed.toggle(Offset.Zero, view))
    }

    @Test fun releaseWithoutCentroidKeepsZoom() {
        val view = Size(1000f, 500f)
        val zoomed = ZoomState(scale = 2f, offset = Offset(100f, 50f))
        assertEquals(zoomed, zoomed.transform(Offset.Unspecified, Offset.Zero, 1f, view))
    }
}
