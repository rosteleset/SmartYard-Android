package com.sesameware.domain.model.response

import com.squareup.moshi.Json

typealias GetHousesResponse = ApiResult<List<HouseData>>

data class HouseData(
    @param:Json(name = "houseId") val houseId: Int,
    @param:Json(name = "number") val number: String
)
