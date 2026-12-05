package com.sesameware.smartyard_oem.ui.main.burger.cityCameras

import android.content.res.Resources
import com.sesameware.domain.model.response.ParkingSummary
import com.sesameware.smartyard_oem.R
import org.threeten.bp.LocalDateTime
import org.threeten.bp.format.DateTimeFormatter

private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val dateFormatter = DateTimeFormatter.ofPattern("dd.MM")

fun ParkingSummary.freeText(resources: Resources): String =
    resources.getString(R.string.parking_card_free, free, capacity)

// Processing time is shown as an absolute time; the date is added when it is not today
fun ParkingSummary.updatedText(resources: Resources, now: LocalDateTime): String {
    val time = processedAtTime
    return if (time.toLocalDate() == now.toLocalDate()) {
        resources.getString(R.string.parking_updated_today, time.format(timeFormatter))
    } else {
        resources.getString(R.string.parking_updated_date, time.format(dateFormatter), time.format(timeFormatter))
    }
}
