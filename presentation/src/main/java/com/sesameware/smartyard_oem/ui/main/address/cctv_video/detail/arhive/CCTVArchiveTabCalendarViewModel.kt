package com.sesameware.smartyard_oem.ui.main.address.cctv_video.detail.arhive

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.sesameware.data.DataModule
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.smartyard_oem.GenericViewModel
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.AvailableRange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.threeten.bp.Instant
import org.threeten.bp.LocalDate
import org.threeten.bp.ZoneId

class CCTVArchiveTabCalendarViewModel(
    private val cctvInteractor: CCTVInteractor
) : GenericViewModel() {
    private val _closedRangeCalendar = MutableLiveData<ClosedRange<LocalDate>>()
    val closedRangeCalendar: LiveData<ClosedRange<LocalDate>> = _closedRangeCalendar
    var endDate: LocalDate = LocalDate.now(ZoneId.of(DataModule.serverTz))
    var startDate: LocalDate = endDate.minusDays(MINUS_DATE)
    val availableRanges = mutableListOf<AvailableRange>()
    private var periodJob: Job? = null

    fun availableRangesForDate(date: LocalDate): List<AvailableRange> =
        availableRanges.filter {
            date.atStartOfDay() < it.endDate && it.startDate < date.plusDays(1).atStartOfDay()
        }

    fun loadPeriod(cameraId: Int) {
        periodJob?.cancel()
        availableRanges.clear()
        publishCalendarRange()
        periodJob = viewModelScope.launch {
            try {
                val periods = cctvInteractor.ranges(cameraId)?.firstOrNull()?.ranges.orEmpty()
                coroutineContext.ensureActive()
                val zone = ZoneId.of(DataModule.serverTz)
                val ranges = periods.filter { it.duration > 0 }.map { period ->
                    val from = period.from.toLong()
                    AvailableRange(
                        period.duration,
                        period.from,
                        Instant.ofEpochSecond(from).atZone(zone).toLocalDateTime(),
                        Instant.ofEpochSecond(from + period.duration.toLong()).atZone(zone).toLocalDateTime()
                    )
                }
                availableRanges.addAll(ranges)
                publishCalendarRange()
            } catch (e: CancellationException) {
                throw e
            } catch (e: com.sesameware.domain.model.CommonErrorThrowable) {
                coroutineContext.ensureActive()
                showGlobalError(e.data.cause)
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                showGlobalError(e)
            }
        }
    }

    private fun publishCalendarRange() {
        val today = LocalDate.now(ZoneId.of(DataModule.serverTz))
        startDate = availableRanges.minByOrNull { it.startDate }?.startDate?.toLocalDate()
            ?: today.minusDays(MINUS_DATE)
        endDate = availableRanges.maxByOrNull { it.endDate }?.endDate?.toLocalDate() ?: today
        _closedRangeCalendar.value = startDate.rangeTo(endDate)
    }

    companion object {
        private const val MINUS_DATE = 6L
    }
}
