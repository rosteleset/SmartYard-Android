package com.sesameware.smartyard_oem

import com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking.parkingRouteUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class ParkingRouteTest {
    @Test fun coordinatesAndLabelInUri() {
        assertEquals(
            "geo:55.750000,37.625000?q=55.750000,37.625000(Parking)",
            parkingRouteUri(55.75f, 37.625f, "Parking")
        )
    }

    @Test fun negativeCoordinatesKeepSign() {
        assertEquals(
            "geo:-33.875000,-70.500000?q=-33.875000,-70.500000(P)",
            parkingRouteUri(-33.875f, -70.5f, "P")
        )
    }

    @Test fun labelEncoded() {
        assertEquals(
            "geo:1.000000,2.000000?q=1.000000,2.000000" +
                "(%D1%83%D0%BB.%20%D0%9B%D0%B5%D0%BD%D0%B8%D0%BD%D0%B0%2C%205%20%2F%20%28P%29)",
            parkingRouteUri(1f, 2f, "ул. Ленина, 5 / (P)")
        )
    }

    @Test fun decimalPointInLocaleWithDecimalComma() {
        val default = Locale.getDefault()
        try {
            Locale.setDefault(Locale("ru", "RU"))
            assertEquals(
                "geo:55.750000,37.625000?q=55.750000,37.625000(P)",
                parkingRouteUri(55.75f, 37.625f, "P")
            )
        } finally {
            Locale.setDefault(default)
        }
    }

    @Test fun noUriWithoutCoordinates() {
        assertNull(parkingRouteUri(Float.NaN, 37.625f, "P"))
        assertNull(parkingRouteUri(55.75f, Float.NaN, "P"))
        assertNull(parkingRouteUri(0f, 0f, "P"))
    }
}
