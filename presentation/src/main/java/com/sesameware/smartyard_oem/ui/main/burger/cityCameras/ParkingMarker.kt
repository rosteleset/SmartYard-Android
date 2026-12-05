package com.sesameware.smartyard_oem.ui.main.burger.cityCameras

import com.sesameware.domain.model.response.CCTVData
import com.sesameware.smartyard_oem.toLatLng
import com.sesameware.smartyard_oem.ui.map.MarkerData
import com.sesameware.smartyard_oem.ui.map.MarkerType
import org.threeten.bp.LocalDateTime

private const val MAX_MARKER_FREE = 99

// Number of Free Spaces as shown on a parking marker
fun parkingMarkerLabel(free: Int): String =
    if (free > MAX_MARKER_FREE) "$MAX_MARKER_FREE+" else free.toString()

// A Parking Camera gets a parking marker with its free count, any other camera the city camera marker
fun CCTVData.toMarkerData(index: Int, now: LocalDateTime): MarkerData {
    val parking = parking ?: return MarkerData(MarkerType.CityCamera, toLatLng(), "", index)
    val type = if (parking.isOld(now)) MarkerType.OldParkingCamera else MarkerType.ParkingCamera
    return MarkerData(type, toLatLng(), "", index, parkingMarkerLabel(parking.free))
}
