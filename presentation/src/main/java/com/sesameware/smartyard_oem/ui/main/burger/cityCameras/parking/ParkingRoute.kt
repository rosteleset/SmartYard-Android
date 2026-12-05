package com.sesameware.smartyard_oem.ui.main.burger.cityCameras.parking

import java.net.URLEncoder
import java.util.Locale

// geo: URI of a Parking Camera for building a route in a maps app; null when the camera has no coordinates
fun parkingRouteUri(latitude: Float, longitude: Float, label: String): String? {
    // Zero coordinates are a data error rather than a real camera location
    if (latitude.isNaN() || longitude.isNaN() || (latitude == 0f && longitude == 0f)) return null
    // Locale.ROOT keeps the decimal point in locales with a decimal comma
    val point = String.format(Locale.ROOT, "%.6f,%.6f", latitude, longitude)
    val encodedLabel = URLEncoder.encode(label, "UTF-8").replace("+", "%20")
    return "geo:$point?q=$point($encodedLabel)"
}
