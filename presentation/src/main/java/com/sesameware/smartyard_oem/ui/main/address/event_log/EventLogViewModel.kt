package com.sesameware.smartyard_oem.ui.main.address.event_log

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.sesameware.data.DataModule
import com.sesameware.domain.interactors.AddressInteractor
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.interactors.FRSInteractor
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.GroupData
import com.sesameware.domain.model.response.MediaServerType
import com.sesameware.domain.model.response.Plog
import com.sesameware.smartyard_oem.Event
import com.sesameware.smartyard_oem.GenericViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.threeten.bp.LocalDate
import org.threeten.bp.LocalDateTime
import org.threeten.bp.ZoneId
import org.threeten.bp.ZonedDateTime
import org.threeten.bp.format.DateTimeFormatter
import timber.log.Timber

data class Flat(
    val flatId: Int,
    val flatNumber: String,
    val frsEnabled: Boolean
)

data class EventDayData(
    val day: LocalDate,
    val eventCount: Int
)

data class TrackedEventData(
    val watcherId: Int,
    val flatId: Int,
    val eventType: Int,
    val eventDetail: String,
    var comments: String
)

/**
 * Камера домофона
 */
data class DoorphoneData(
    val url: String,
    val token: String,
    val serverType: MediaServerType,
    val hasSound: Boolean
)

class EventLogViewModel(
    private val addressInteractor: AddressInteractor,
    private val frsInteractor: FRSInteractor,
    private val cctvInteractor: CCTVInteractor
) : GenericViewModel() {

    var address: String = ""  //адрес дома
    var flatsAll = listOf<Flat>()  //список всех доступных пользователю квартир

    private var isLoading = false
    private val _progress = MutableLiveData<Boolean>()
    val progress: LiveData<Boolean>
        get() = _progress

    //для фильтра журнала событий
    var filterEventType = mutableSetOf(
        Plog.EVENT_DOOR_PHONE_CALL_ANSWERED,
        Plog.EVENT_DOOR_PHONE_CALL_UNANSWERED,
        Plog.EVENT_OPEN_BY_KEY,
        Plog.EVENT_OPEN_FROM_APP,
        Plog.EVENT_OPEN_BY_FACE,
        Plog.EVENT_OPEN_BY_CODE,
        Plog.EVENT_OPEN_GATES_BY_CALL,
        Plog.EVENT_OPEN_GATES_BY_VEHICLE)  //по-умолчанию все типы событий

    private var cacheEvents = hashMapOf<String, MutableList<Plog>>()

    private var _eventDaysFilter = mutableListOf<EventDayData>()  //список дат по событиям фильтра
    var eventDaysFilter = mutableListOf<EventDayData>()
    var filterFlat: Flat? = null  //по умолчанию все квартиры
    private var _eventsByDaysFilter = hashMapOf<LocalDate, MutableList<Plog>>()  //все события по датам фильтра
    var eventsByDaysFilter = hashMapOf<LocalDate, MutableList<Plog>>()

    private var _lastLoadedDayFilterIndex = -1
    var lastLoadedDayFilterIndex = MutableLiveData(-1)  //индекс последнего запрошенного дня с событиями из eventDaysFilter

    var currentEventItem: Pair<LocalDate, Int>? = null
    var currentEventDayFilter: LocalDate? = null

    var camMapData = hashMapOf<Int, DoorphoneData>()
    var altCamData = hashMapOf<Int, DoorphoneData>()
    var camMapDataByEntrance = hashMapOf<Int, DoorphoneData>()

    suspend fun getEventHlsUrl(doorphone: DoorphoneData, time: LocalDateTime, durationSeconds: Long): String {
        val cctvData = CCTVData(
            id = -1,
            name = "",
            latitude = null,
            longitude = null,
            token = doorphone.token,
            url = doorphone.url,
            _serverType = doorphone.serverType.value,
            _hasSound = doorphone.hasSound
        )
        val timestampMs = ZonedDateTime.of(time, ZoneId.of(DataModule.serverTz)).toInstant().toEpochMilli()
        return try {
            cctvInteractor.getArchiveStreamUrl(cctvData, timestampMs, durationSeconds, DataModule.serverTz)
        } catch (e: Exception) {
            ""
        }
    }

    var faceIdToUrl = hashMapOf<Int, String>()
    var faceIdToGroupId = hashMapOf<Int, Int>()
    var groupIdToName = hashMapOf<Int, String>()
    var trackedEvents = hashMapOf<String, TrackedEventData>()

    var newFaceId = MutableLiveData<Event<Pair<Int, Plog>>>()
    var removeFaceId = MutableLiveData<Event<Pair<Int, Plog>>>()
    var newTrackedEvent = MutableLiveData<Event<Pair<Int, TrackedEventData>>>()
    var removeTrackedEvent = MutableLiveData<Event<Pair<Int, String>>>()

    init {
        camMap()
        getAllFaces()
    }

    private fun camMap() {
        camMapData.clear()
        altCamData.clear()
        camMapDataByEntrance.clear()
        viewModelScope.withProgress(progress = null) {
            val data = hashMapOf<Int, DoorphoneData>()
            val altData = hashMapOf<Int, DoorphoneData>()
            val dataByEntrance = hashMapOf<Int, DoorphoneData>()
            val result = addressInteractor.camMap()
            result?.data?.forEach {
                data[it.domophoneId] = DoorphoneData(it.url, it.token, it.serverType, it.hasSound)
                it.entranceId?.let { entranceId ->
                    dataByEntrance[entranceId] = DoorphoneData(it.url, it.token, it.serverType, it.hasSound)
                }
                it.altCameras?.forEach { camera ->
                    altData[camera.cameraId] = DoorphoneData(camera.url, camera.token, camera.serverType, it.hasSound)
                }
            }
            withContext(Dispatchers.Main) {
                camMapData = HashMap(data)
                altCamData = HashMap(altData)
                camMapDataByEntrance = HashMap(dataByEntrance)
            }
        }
    }

    fun getAllFaces() {
        viewModelScope.withProgress(progress = null) {
            val q = hashMapOf<Int, String>()
            val faceToGroup = hashMapOf<Int, Int>()
            val groups = hashMapOf<Int, String>()
            flatsAll.forEach { flat ->
                if (DataModule.providerConfig.hasFaceGroups) {
                    val groupsRes = addressInteractor.listGroups(flat.flatId)
                    groupsRes?.data?.forEach { groupData ->
                        groups[groupData.groupId] = groupData.groupName
                    }
                }
                val res = frsInteractor.listFaces(flat.flatId)
                res?.data?.forEach { faceData ->
                    q[faceData.faceId.toInt()] = faceData.faceImage
                    faceData.groupId?.let {
                        faceToGroup[faceData.faceId.toInt()] = it
                    }
                }
            }
            withContext(Dispatchers.Main) {
                faceIdToUrl = HashMap(q)
                faceIdToGroupId = HashMap(faceToGroup)
                groupIdToName = HashMap(groups)
            }
        }
    }

    fun getTrackedEvents() {
        if (!DataModule.providerConfig.hasEventsTracking) {
            trackedEvents = HashMap()
            return
        }

        viewModelScope.withProgress(progress = null) {
            val q = hashMapOf<String, TrackedEventData>()
            flatsAll.forEach {
                val res = addressInteractor.getTrackedEvents(it.flatId)
                res?.data?.forEach { trackedEvent ->
                    q["${trackedEvent.flatId}_${trackedEvent.eventType}_${trackedEvent.eventDetail ?: ""}"] =
                        TrackedEventData(trackedEvent.watcherId, trackedEvent.flatId, trackedEvent.eventType, trackedEvent.eventDetail ?: "", trackedEvent.comments ?: "")
                }
            }
            withContext(Dispatchers.Main) {
                trackedEvents = HashMap(q)
            }
        }
    }

    fun getEventItemCountTillDay(day: LocalDate): Int {
        var count = 0
        eventDaysFilter.forEach {
            if (it.day >= day) {
                count += it.eventCount
            } else {
                return count
            }
        }

        return count
    }

    fun getEventDayFilterIndex(day: LocalDate): Int {
        eventDaysFilter.forEachIndexed { index, eventDayData ->
            if (eventDayData.day <= day) {
                return index
            }
        }

        return -1
    }

    fun loadEventDaysFilter() {
        if (isLoading) {
            return
        }

        isLoading = true

        eventDaysFilter.clear()
        eventsByDaysFilter.clear()
        _lastLoadedDayFilterIndex = -1

        _progress.postValue(true)
        viewModelScope.withProgress(progress = null /* _progress */) {
            _eventDaysFilter.clear()
            _eventsByDaysFilter.clear()

            val selectedFlats = getSelectedFlats()

            val allFlatsDayToEventCount = getAllFlatsDayToEventCount(selectedFlats)

            allFlatsDayToEventCount.keys.sortedDescending().forEach {
                _eventDaysFilter.add(EventDayData(it, allFlatsDayToEventCount[it] ?: 0))
            }

            withContext(Dispatchers.Main) {
                eventDaysFilter = _eventDaysFilter.toMutableList()
                Timber.d("__Q__ eventDaysFilter = $eventDaysFilter")
                isLoading = false
                _progress.postValue(false)
            }

            loadMoreEvents()
        }
    }

    private suspend fun getAllFlatsDayToEventCount(flats: List<Flat>): HashMap<LocalDate, Int> {
        val allFlatsDayToEventCount = hashMapOf<LocalDate, Int>()

        flats.forEach { flat ->
            try {
                addressInteractor.plogDays(flat.flatId, filterEventType)?.let { response ->
                    response.data.forEach { plogDays ->
                        val day =
                            LocalDate.parse(plogDays.day, DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                        val newFlatEventsCount = plogDays.eventCount
                        if (allFlatsDayToEventCount.containsKey(day)) {
                            val previousFlatEventsCount = allFlatsDayToEventCount[day] ?: 0
                            allFlatsDayToEventCount[day] =
                                previousFlatEventsCount + newFlatEventsCount
                        } else {
                            allFlatsDayToEventCount[day] = newFlatEventsCount
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return allFlatsDayToEventCount
    }

    private fun getSelectedFlats(): MutableList<Flat> {
        var flats = mutableListOf<Flat>()
        if (filterFlat == null) {
            flats = flatsAll.toMutableList()
        } else {
            flats.add(filterFlat!!)
        }
        return flats
    }

    fun loadMoreEvents() {
        if (isLoading) {
            return
        }

        Timber.d("__Q__ call getMoreEvents")

        val days = determineDaysToLoad()

        loadEventsByDays(days)
    }

    private fun determineDaysToLoad(): MutableList<LocalDate> {
        var eventCount = 0
        val days = mutableListOf<LocalDate>()
        var canBreak = false
        var canBreak2 = (currentEventDayFilter == null)
        while (_lastLoadedDayFilterIndex < _eventDaysFilter.size - 1) {
            _lastLoadedDayFilterIndex++

            if (!canBreak2) {
                currentEventDayFilter?.let { dayToShow ->
                    if (_eventDaysFilter[_lastLoadedDayFilterIndex].day <= dayToShow) {
                        canBreak2 = true
                        eventCount = 0
                    }
                }
            }

            eventCount += _eventDaysFilter[_lastLoadedDayFilterIndex].eventCount
            days.add(_eventDaysFilter[_lastLoadedDayFilterIndex].day)
            if (eventCount > EVENT_COUNT_CHUNK) {
                canBreak = true
            }

            if (canBreak && canBreak2) {
                break
            }
        }
        return days
    }

    fun loadMoreEvents(days: List<LocalDate>) {
        if (isLoading) {
            return
        }

        Timber.d("__Q__ call getMoreEvents2")
        if (days.isNotEmpty()) {
            _lastLoadedDayFilterIndex += days.size
        }

        if (_lastLoadedDayFilterIndex > _eventDaysFilter.size - 1) {
            _lastLoadedDayFilterIndex = _eventDaysFilter.size - 1
        }

        loadEventsByDays(days)
    }

    private fun loadEventsByDays(days: List<LocalDate>) {
        Timber.d("__Q__ getEvents: $days")
        isLoading = true
        viewModelScope.withProgress(progress = _progress) {
            days.forEach {day ->
                _eventsByDaysFilter[day] = mutableListOf()

                val selectedFlats = getSelectedFlats()

                selectedFlats.forEach {flat ->
                    addNewEventsByDay(day, flat)
                }

                _eventsByDaysFilter[day]?.sortByDescending {eventLogData ->
                    eventLogData.date
                }
            }

            withContext(Dispatchers.Main) {
                eventsByDaysFilter = HashMap(_eventsByDaysFilter)
                lastLoadedDayFilterIndex.value = _lastLoadedDayFilterIndex
                isLoading = false
            }
        }
    }

    private suspend fun addNewEventsByDay(
        day: LocalDate,
        flat: Flat
    ) {
        try {
            val dayFormat = day.format(DateTimeFormatter.ofPattern(DAY_FORMAT))
            val cacheKey = "${dayFormat}_${flat.flatId}"
            if (cacheEvents.containsKey(cacheKey) && day != LocalDate.now()) {
                Timber.d("__Q__ from cache $cacheKey")
                cacheEvents[cacheKey]?.let { logDataList ->
                    logDataList.forEach { logElement ->
                        logElement.flatId = flat.flatId
                        if (filterEventType.contains(logElement.eventType)) {
                            _eventsByDaysFilter.getOrPut(day) { mutableListOf() }
                                .add(logElement)
                        }
                    }
                }
            } else {
                Timber.d("__Q__ from server $cacheKey")
                cacheEvents[cacheKey] = mutableListOf()
                addressInteractor.plog(flat.flatId, dayFormat)?.let { plogResponse ->
                    plogResponse.data.forEach { plog ->
                        plog.flatId = flat.flatId
                        if (flat.flatNumber.isNotEmpty()) {
                            plog.address = address + ", ${flat.flatNumber}"
                        } else {
                            plog.address = address
                        }
                        if (plog.mechanizmaDescription.isNotEmpty()) {
                            plog.address += " [${plog.mechanizmaDescription}]"
                        }
                        plog.frsEnabled = flat.frsEnabled
                        if (plog.eventType == Plog.EVENT_OPEN_BY_FACE && plog.detailX?.groupName.isNullOrEmpty()) {
                            val faceId = plog.detailX?.faceId?.toIntOrNull()
                            if (faceId != null) {
                                val groupId = faceIdToGroupId[faceId] ?: plog.detailX?.groupId
                                if (groupId != null) {
                                    val groupName = groupIdToName[groupId]
                                    if (groupName != null) {
                                        plog.detailX?.let { detail ->
                                            val newDetail = detail.copy(groupName = groupName, groupId = groupId)
                                            plog.detailX = newDetail
                                        }
                                    }
                                }
                            }
                        }
                        cacheEvents.getOrPut(cacheKey) { mutableListOf() }.add(plog)
                        if (filterEventType.contains(plog.eventType)) {
                            _eventsByDaysFilter.getOrPut(day) { mutableListOf() }
                                .add(plog)
                        }
                    }
                }
            }
        } catch (_: Throwable) {

        }
    }

    fun dislike(position: Int, plog: Plog) {
        viewModelScope.withProgress(progress = null) {
            frsInteractor.disLike(plog.uuid, null, null)
            plog.detailX?.groupId = null
            plog.detailX?.groupName = null
            removeFaceId.postValue(Event(Pair(position, plog)))
        }
    }

    fun listGroups(flatId: Int, callback: (List<GroupData>) -> Unit) {
        viewModelScope.withProgress(progress = null) {
            val res = addressInteractor.listGroups(flatId)
            withContext(Dispatchers.Main) {
                callback(res?.data ?: emptyList())
            }
        }
    }

    fun like(position: Int, plog: Plog, groupId: Int? = null, groupName: String? = null) {
        viewModelScope.withProgress(progress = null) {
            frsInteractor.like(plog.uuid, "")?.data?.faceId?.let { faceId ->
                plog.detailX?.faceId = faceId
                plog.detailX?.groupId = groupId
                plog.detailX?.groupName = groupName
                if (groupId != null && groupId != 0) {
                    frsInteractor.attachFaceToGroup(faceId.toInt(), groupId.toString())
                    // Refresh faces and groups
                    getAllFaces()
                }
            }
            newFaceId.postValue(Event(Pair(position, plog)))
        }
    }

    fun likeWithNewGroup(position: Int, plog: Plog, groupName: String) {
        viewModelScope.withProgress(progress = null) {
            val flatId = plog.flatId ?: return@withProgress
            val addGroupRes = addressInteractor.addGroup(flatId, groupName)
            val groupId = addGroupRes?.data?.groupId
            if (groupId != null) {
                frsInteractor.like(plog.uuid, "")?.data?.faceId?.let { faceId ->
                    plog.detailX?.faceId = faceId
                    plog.detailX?.groupId = groupId
                    plog.detailX?.groupName = groupName
                    frsInteractor.attachFaceToGroup(faceId.toInt(), groupId.toString())
                    getAllFaces()
                }
            }
            newFaceId.postValue(Event(Pair(position, plog)))
        }
    }

    fun trackEvent(position: Int, flatId: Int, eventType: Int, eventDetail: String, comments: String) {
        viewModelScope.withProgress(progress = null) {
            val watcherId = addressInteractor.trackEvent(flatId, eventType, eventDetail, comments)?.data?.watcherId
            if (watcherId != null) {
                newTrackedEvent.postValue(Event(Pair(position, TrackedEventData(watcherId, flatId, eventType, eventDetail, comments))))
            }
        }
    }

    fun untrackEvent(position: Int, watcherId: Int, key: String) {
        viewModelScope.withProgress(progress = null) {
            addressInteractor.untrackEvent(watcherId)
            removeTrackedEvent.postValue(Event(Pair(position, key)))
        }
    }

    companion object {
        const val DAY_FORMAT = "yyyy-MM-dd"
        const val EVENT_COUNT_CHUNK = 10
        const val EVENT_VIDEO_BACK_SECONDS = 1 * 60L
        const val EVENT_VIDEO_DURATION_SECONDS = EVENT_VIDEO_BACK_SECONDS * 2
        const val SEEK_STEP = 10_000L  // интервал перемотки в миллисекундах видео в деталях события при двойном тапе
        const val EVENT_LOG_KEEPING_MONTHS = 6L  // период хранения журнала событий в месяцах
    }
}
