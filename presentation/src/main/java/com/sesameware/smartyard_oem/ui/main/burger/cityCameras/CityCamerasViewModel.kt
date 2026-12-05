package com.sesameware.smartyard_oem.ui.main.burger.cityCameras

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.sesameware.data.DataModule
import com.sesameware.data.prefs.PreferenceStorage
import org.osmdroid.util.BoundingBox
import org.threeten.bp.LocalDate
import org.threeten.bp.LocalTime
import org.threeten.bp.format.DateTimeFormatter
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.interactors.GeoInteractor
import com.sesameware.domain.interactors.IssueInteractor
import com.sesameware.domain.model.request.CreateIssuesRequest
import com.sesameware.domain.model.request.CreateIssuesRequestV2
import com.sesameware.domain.model.request.IssueTypeV2
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.CCTVYoutubeData
import com.sesameware.domain.model.response.ParkingSummary
import com.sesameware.domain.utils.listenerEmpty
import com.sesameware.smartyard_oem.ui.main.BaseIssueViewModel
import com.sesameware.smartyard_oem.ui.main.IssueOrigin
import com.sesameware.smartyard_oem.ui.common.player.StreamSourceConfig
import com.sesameware.smartyard_oem.ui.common.player.streamConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

class CityCamerasViewModel(
    private val state: SavedStateHandle,
    private val cctvInteractor: CCTVInteractor,
    geoInteractor: GeoInteractor,
    issueInteractor: IssueInteractor,
    private val preferenceStorage: PreferenceStorage
) : BaseIssueViewModel(geoInteractor, issueInteractor) {
    var cameraList = listOf<CCTVData>()
    val chosenCamera = state.getLiveData<CCTVData?>(chosenCityCamera_Key, null)
    var eventList = mutableListOf<CCTVYoutubeData>()
        private set
    private val _events = MutableLiveData<List<CCTVYoutubeData>>(emptyList())
    val events: LiveData<List<CCTVYoutubeData>> get() = _events
    private val _eventsError = MutableLiveData<Exception?>(null)
    val eventsError: LiveData<Exception?> get() = _eventsError
    private val _streamConfig = MutableLiveData<StreamSourceConfig?>(null)
    val streamConfig: LiveData<StreamSourceConfig?> get() = _streamConfig
    private val _streamError = MutableLiveData<Exception?>(null)
    val streamError: LiveData<Exception?> get() = _streamError
    private val _streamLoading = MutableLiveData(false)
    val streamLoading: LiveData<Boolean> get() = _streamLoading
    private var streamJob: Job? = null
    private var eventsJob: Job? = null
    private val _isFullScreen = MutableLiveData<Boolean>(false)
    val isFullscreen: LiveData<Boolean> get() = _isFullScreen
    var camerasBoundingBox: BoundingBox? = null

    // Parking Summaries newer than overview, by camera id, taken from cctv/parking responses
    private val _parkingSummaries = MutableLiveData<Map<Int, ParkingSummary>>(emptyMap())
    val parkingSummaries: LiveData<Map<Int, ParkingSummary>> get() = _parkingSummaries

    fun setFullscreen(flag: Boolean) {
        _isFullScreen.value = flag
    }

    // Ready URLs are not saved: Forpost links may only be used once.
    fun loadCamera(camera: CCTVData) {
        streamJob?.cancel()
        _streamConfig.value = null
        _streamError.value = null
        _streamLoading.value = true
        streamJob = viewModelScope.launch {
            try {
                val config = cctvInteractor.streamConfig(camera)
                coroutineContext.ensureActive()
                _streamConfig.value = config
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                _streamError.value = e
            } finally {
                if (coroutineContext[Job]?.isActive == true) {
                    _streamLoading.value = false
                }
            }
        }
    }

    fun clearCameraScreen() {
        streamJob?.cancel()
        streamJob = null
        eventsJob?.cancel()
        eventsJob = null
        _streamConfig.value = null
        _streamError.value = null
        _streamLoading.value = false
        _eventsError.value = null
        eventList = mutableListOf()
        _events.value = emptyList()
    }

    fun getCityCameras(onComplete: listenerEmpty) {
        viewModelScope.withProgress {
            cctvInteractor.getCCTVOverview()?.let {
                cameraList = it.toList().filter { cityCamera ->
                    cityCamera.latitude != null && cityCamera.longitude != null
                }
                onComplete()
            }
        }
    }

    fun updateParkingSummary(cameraId: Int, summary: ParkingSummary) {
        _parkingSummaries.value = _parkingSummaries.value.orEmpty() + (cameraId to summary)
    }

    // The latest known Parking Summary of a camera, or null for an ordinary city camera
    fun parkingSummary(camera: CCTVData): ParkingSummary? =
        camera.parking?.let { _parkingSummaries.value?.get(camera.id) ?: it }

    fun chooseCityCamera(index: Int) {
        if (0 <= index && index < cameraList.size) {
            state.set(chosenCityCamera_Key, cameraList[index])
        }
    }

    fun getEvents(id: Int?) {
        eventsJob?.cancel()
        _eventsError.value = null
        eventList = mutableListOf()
        _events.value = emptyList()
        eventsJob = viewModelScope.launch {
            try {
                val events = cctvInteractor.getCCTVYoutube(id).orEmpty()
                    .sortedByDescending { it.eventTime }
                coroutineContext.ensureActive()
                eventList = events.toMutableList()
                _events.value = events
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                _eventsError.value = e
            }
        }
    }

    fun createIssue(recordDate: LocalDate, recordTime: LocalTime, duration: Int, comments: String) {
        if (DataModule.providerConfig.issuesVersion != "2") {
            createIssueV1(recordDate, recordTime, duration, comments)
        } else {
            createIssueV2(recordDate, recordTime, duration, comments)
        }
    }

    private fun createIssueV1(recordDate: LocalDate, recordTime: LocalTime, duration: Int, comments: String) {
        val summary = "Авто: Запрос на получение видеофрагмента с архива"
        val description =
            "Обработать запрос на добавление видеофрагмента из архива видовой видеокамеры ${chosenCamera.value?.name} (id = ${chosenCamera.value?.id}) по параметрам: дата: ${recordDate.format(
                DateTimeFormatter.ofPattern("d.MM.yyyy"))}, время: ${recordTime.format(
                DateTimeFormatter.ofPattern("HH-mm"))}, продолжительность фрагмента: $duration минут. Комментарий пользователя: $comments."
        val x10011 = "-5"
        val x12440 = "Приложение"
        super.createIssue(
            summary,
            description,
            null,
            CreateIssuesRequest.CustomFields(x10011 = x10011, x12440 = x12440),
            CreateIssuesRequest.TypeAction.ACTION3,
            origin
        )
    }

    private fun createIssueV2(recordDate: LocalDate, recordTime: LocalTime, duration: Int, comments: String) {
        val issue = CreateIssuesRequestV2(
            type = IssueTypeV2.REQUEST_FRAGMENT,
            userName = preferenceStorage.userName.toString(),
            cameraName = chosenCamera.value?.name,
            cameraId = chosenCamera.value?.id.toString(),
            fragmentDate = recordDate.format(DateTimeFormatter.ofPattern("d.MM.yyyy")),
            fragmentTime = recordTime.format(DateTimeFormatter.ofPattern("HH-mm")),
            fragmentDuration = duration.toString(),
            comments = comments
        )
        super.createIssueV2(issue)
    }

    companion object {
        private const val chosenCityCamera_Key = "chosenCityCamera_Key"
        private val origin = IssueOrigin.CITY_CAMERAS

        //количество подгружаемых происшествий
        const val CHUNK_ITEM_COUNT = 8

        //глубина записи архива в днях
        const val RECORD_DEPTH_DAYS = 7L
    }
}
