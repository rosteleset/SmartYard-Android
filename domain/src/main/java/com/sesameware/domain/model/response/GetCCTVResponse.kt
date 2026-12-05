package com.sesameware.domain.model.response

import android.os.Parcelable
import com.squareup.moshi.Json
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import org.threeten.bp.Instant
import org.threeten.bp.LocalDateTime
import org.threeten.bp.ZoneId
import org.threeten.bp.format.DateTimeFormatter

typealias CCTVGetResponse = ApiResult<List<CCTVData>>
typealias CCTVTreeResponse = ApiResult<CCTVDataNode>
typealias CCTVYoutubeResponse = ApiResult<List<CCTVYoutubeData>>
typealias CCTVRangesResponse = ApiResult<List<RangeObject>>

@Parcelize
data class CCTVData(
    @param:Json(name = "id") val id: Int,
    @param:Json(name = "name") val name: String,
    @param:Json(name = "lat") val latitude: Double?,
    @param:Json(name = "lon") val longitude: Double?,
    @param:Json(name = "token") val token: String,
    @param:Json(name = "url") val url: String,
    @param:Json(name = "serverType") val _serverType: String?,
    @param:Json(name = "hasSound") val _hasSound: Boolean?,
    @param:Json(name = "parking") val parking: ParkingSummary? = null, // present only for a Parking Camera
    @Transient val previewCacheTimestamp: Long = System.currentTimeMillis()
) : Parcelable {
    val serverType: MediaServerType get() = MediaServerType.from(_serverType)
    val hasSound: Boolean get() = _hasSound ?: true


}

@Parcelize
data class CCTVYoutubeData(
    @param:Json(name = "id") val id: Int,
    @param:Json(name = "eventTime") val eventTime: String,
    @param:Json(name = "title") val title: String,
    @param:Json(name = "description") val description: String,
    @param:Json(name = "thumbnailsDefault") val thumbnailsDefault: String,
    @param:Json(name = "thumbnailsMedium") val thumbnailsMedium: String,
    @param:Json(name = "thumbnailsHigh") val thumbnailsHigh: String,
    @param:Json(name = "url") val url: String
) : Parcelable

enum class MediaServerType(val value: String) {
    SESAMEWARE("sesameware"),
    FLUSSONIC("flussonic"),
    NIMBLE("nimble"),
    MACROSCOP("macroscop"),
    FORPOST("forpost");

    companion object {
        fun from(value: String?): MediaServerType =
            MediaServerType.entries.find { it.value == value } ?: SESAMEWARE
    }
}

@Parcelize
data class CCTVDataNode(
    @param:Json(name = "groupId") val groupId: Int = DEFAULT_GROUP_ID,
    @param:Json(name = "groupName") val groupName: String?,
    @param:Json(name = "type") val _type: String?,
    @param:Json(name = "childGroups") val childGroups: List<CCTVDataNode>?,
    @param:Json(name = "cameras") val cameras: List<CCTVData>?
) : Parcelable {
    val type: CCTVRepresentationType
        get() = CCTVRepresentationType.from(_type)

    companion object {
        const val DEFAULT_GROUP_ID = -1
    }
}

enum class CCTVRepresentationType(val value: String) {
    MAP("map"),
    LIST("list");

    companion object {
        fun from(value: String?): CCTVRepresentationType =
            CCTVRepresentationType.entries.find { it.value == value } ?: MAP
    }
}
