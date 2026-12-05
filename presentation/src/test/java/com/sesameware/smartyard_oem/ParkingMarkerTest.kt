package com.sesameware.smartyard_oem

import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parkingMarkerLabel
import org.junit.Assert.assertEquals
import org.junit.Test

class ParkingMarkerTest {
    @Test fun freeCountShownAsIs() {
        assertEquals("0", parkingMarkerLabel(0))
        assertEquals("5", parkingMarkerLabel(5))
        assertEquals("99", parkingMarkerLabel(99))
    }

    @Test fun largeFreeCountCapped() {
        assertEquals("99+", parkingMarkerLabel(100))
    }
}
