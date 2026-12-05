package com.sesameware.domain.model.request

import com.squareup.moshi.Json

data class CCTVParkingRequest(
    @param:Json(name = "cameraId") val cameraId: Int
)
