package com.sesameware.domain.model.response

import android.os.Parcelable
import com.squareup.moshi.Json
import kotlinx.parcelize.Parcelize
import org.threeten.bp.Duration
import org.threeten.bp.LocalDateTime
import org.threeten.bp.format.DateTimeFormatter

typealias CCTVParkingResponse = ApiResult<ParkingDetail>

/**
 * Short state of a Parking Camera from cctv/overview: total Capacity,
 * number of Free Spaces and the processing time.
 */
@Parcelize
data class ParkingSummary(
    @param:Json(name = "capacity") val capacity: Int,
    @param:Json(name = "free") val free: Int,
    @param:Json(name = "processedAt") val processedAt: String // server time, yyyy-MM-dd HH:mm:ss
) : Parcelable {
    val processedAtTime: LocalDateTime
        get() = LocalDateTime.parse(processedAt, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

    // An Old summary is still shown, but marked as possibly not matching the parking now
    fun isOld(now: LocalDateTime): Boolean =
        Duration.between(processedAtTime, now) > OLD_THRESHOLD

    companion object {
        val OLD_THRESHOLD: Duration = Duration.ofMinutes(30)
    }
}

/**
 * Everything needed to draw one Parking Camera from cctv/parking.
 * All coordinates are pixels of the processed frame (frameWidth x frameHeight).
 */
data class ParkingDetail(
    @param:Json(name = "processedAt") val processedAt: String, // server time, yyyy-MM-dd HH:mm:ss
    @param:Json(name = "frameWidth") val frameWidth: Int,
    @param:Json(name = "frameHeight") val frameHeight: Int,
    @param:Json(name = "frameUrl") val frameUrl: String, // answers 404 once the frame is replaced by the next cycle
    @param:Json(name = "capacity") val capacity: Int,
    @param:Json(name = "free") val free: Int,
    @param:Json(name = "areas") val areas: List<ParkingArea>
) {
    val summary: ParkingSummary
        get() = ParkingSummary(capacity, free, processedAt)
}

data class ParkingArea(
    @param:Json(name = "name") val name: String,
    @param:Json(name = "capacity") val capacity: Int,
    @param:Json(name = "points") val points: List<ParkingPoint>, // outline, 4 or more points
    @param:Json(name = "freeSpaces") val freeSpaces: List<List<ParkingPoint>> // one polygon per Free Space
) {
    val free: Int
        get() = freeSpaces.size
}

data class ParkingPoint(
    @param:Json(name = "x") val x: Float,
    @param:Json(name = "y") val y: Float
)
