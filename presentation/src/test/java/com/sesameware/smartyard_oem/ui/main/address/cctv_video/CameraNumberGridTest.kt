package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import org.junit.Assert.*
import org.junit.Test

class CameraNumberGridTest {
    private fun grid(width: Int = 400, height: Int = 200) =
        CameraNumberGrid.measure(width, height, 36, 28, 28, 24)!!

    @Test fun usesMeasuredViewportAndPreservesDesignSpacing() {
        val grid = grid()
        assertEquals(5, grid.columns)
        assertEquals(3, grid.rows)
        assertEquals(15, grid.capacity)
        assertTrue(grid.horizontalGap >= 28)
        assertTrue(grid.verticalGap >= 24)
        assertTrue(2 * grid.inset + grid.columns * grid.buttonSize + (grid.columns - 1) * grid.horizontalGap <= grid.width)
        assertTrue(grid.rows * grid.buttonSize + (grid.rows - 1) * grid.verticalGap <= grid.height)
    }

    @Test fun narrowViewportReducesColumnsAndRetainsAtLeastOneCell() {
        val grid = grid(36, 36)
        assertEquals(1, grid.columns)
        assertEquals(1, grid.rows)
        assertEquals(0, grid.inset)
    }

    @Test fun postponesUnmeasuredOrInfeasibleLayouts() {
        assertNull(CameraNumberGrid.measure(0, 0, 36, 28, 28, 24))
        assertNull(CameraNumberGrid.measure(35, 200, 36, 28, 28, 24))
        assertNull(CameraNumberGrid.measure(400, 35, 36, 28, 28, 24))
    }

    @Test fun partialLastPageKeepsTheSameGeometry() {
        val grid = grid()
        assertEquals(0, grid.pageCount(0))
        assertEquals(1, grid.pageCount(15))
        assertEquals(2, grid.pageCount(16))
        assertEquals(1, grid.pageFor(15))
        assertEquals(5, grid.columns)
    }

    @Test fun selectedCameraMapsToNewPageAfterResize() {
        val wide = grid()
        val narrow = grid(180, 100)
        assertEquals(0, wide.pageFor(14))
        assertEquals(3, narrow.pageFor(14))
        assertEquals(2, narrow.columns)
        assertEquals(2, narrow.rows)
    }

    @Test fun repeatedMeasurementIsStable() {
        assertEquals(grid(), grid())
    }

    @Test fun feasibleSizesNeverClipOrViolateMinimumGaps() {
        for (width in 36..600 step 7) {
            for (height in 36..400 step 11) {
                val grid = grid(width, height)
                assertTrue(grid.columns >= 1 && grid.rows >= 1)
                assertTrue(2 * grid.inset + grid.columns * 36 + (grid.columns - 1) * grid.horizontalGap <= width)
                assertTrue(grid.rows * 36 + (grid.rows - 1) * grid.verticalGap <= height)
                if (grid.columns > 1) assertTrue(grid.horizontalGap >= 28)
                if (grid.rows > 1) assertTrue(grid.verticalGap >= 24)
            }
        }
    }

    @Test fun staleIdleCannotOverwriteDistantSelection() {
        val selection = CameraCarouselSelection()
        selection.request(40)
        assertFalse(selection.acceptSnap(0))
        assertFalse(selection.acceptSnap(12))
        assertEquals(40, selection.pendingTarget)
        assertTrue(selection.acceptSnap(40))
        assertNull(selection.pendingTarget)
    }

    @Test fun latestRapidClickWins() {
        val selection = CameraCarouselSelection()
        selection.request(40)
        selection.request(3)
        assertFalse(selection.acceptSnap(40))
        assertTrue(selection.acceptSnap(3))
    }

    @Test fun deliberateSwipeCancelsPendingProgrammaticSelection() {
        val selection = CameraCarouselSelection()
        selection.request(40)
        selection.onUserDrag()
        assertTrue(selection.acceptSnap(5))
    }
}
