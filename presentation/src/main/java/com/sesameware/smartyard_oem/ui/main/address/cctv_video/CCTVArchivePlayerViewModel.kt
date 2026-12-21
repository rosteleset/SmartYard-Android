package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment.DIRECTORY_DOWNLOADS
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.sesameware.data.DataModule
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.model.response.CCTVData
import com.sesameware.domain.model.response.MediaServerType
import com.sesameware.smartyard_oem.ui.common.player.CCTVPreview
import com.sesameware.lib.TimeInterval
import com.sesameware.smartyard_oem.Event
import com.sesameware.smartyard_oem.GenericViewModel
import com.sesameware.smartyard_oem.clamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.threeten.bp.LocalDateTime
import org.threeten.bp.ZoneId
import org.threeten.bp.ZonedDateTime
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.net.URL

class CCTVArchivePlayerViewModel(
    private val cctvInteractor: CCTVInteractor
) : GenericViewModel() {

    private var videoLoaderVisibility = false
    val videoLoaderVisible = MutableLiveData<Event<Boolean>>()
    val playState = MutableLiveData(false)
    val playSpeed = MutableLiveData(1.0)
    val uiMode = MutableLiveData(UiMode.Play)
    val alertEvent = MutableLiveData<Event<Int>>()
    val playbackState = MutableLiveData(ArchivePlaybackController.State())
    val changePlayerInterval = MutableLiveData<PlayerIntervalChangeData>()
    val changeTrimInterval = MutableLiveData<Event<TrimmerIntervalChangeData>>()
    lateinit var mCurrentPlayerInterval: TimeInterval
    private var mCurrentSelection: TimeInterval? = null
    private val thumbDebounce = Debounce<Double>()

    private var currentPositionInMs: Long = 0

    // URL адреса для Glide во Фрагменте
    val playerMaskUrls = MutableLiveData<List<CCTVPreview>>()
    val trimmerMaskUrls = MutableLiveData<List<CCTVPreview>>()
    val trimmerPreviewUrl = MutableLiveData<CCTVPreview>()

    val shiftPickerPosition = MutableLiveData<Event<Long>>()
    val positionRecyclerViewInterval = MutableLiveData(0)

    private var availableRanges = mutableListOf<AvailableRange>()
    private lateinit var chosenCamera: CCTVData

    fun initialize(camera: CCTVData) {
        chosenCamera = camera
        trimmerPreviewUrl.value = CCTVPreview(camera)
        Timber.tag("CCTVArchivePreview").d(
            "initialize mode=%s currentPositionMs=%s serverTz=%s",
            uiMode.value, currentPositionInMs, DataModule.serverTz
        )
    }

    val requiresFreshHlsUrl: Boolean get() = cctvInteractor.playbackPolicy(chosenCamera) ==
        com.sesameware.domain.model.response.CCTVPlaybackPolicy.FRESH_HLS_PER_ATTEMPT

    val seekMode: ArchivePlaybackController.SeekMode
        get() = when (chosenCamera.serverType) {
            MediaServerType.MACROSCOP, MediaServerType.FORPOST -> ArchivePlaybackController.SeekMode.REOPEN_STREAM
            else -> ArchivePlaybackController.SeekMode.LOCAL
        }

    suspend fun resolveArchiveSource(fromMs: Long, durationSec: Long): String {
        val url = cctvInteractor.getArchiveStreamUrl(chosenCamera, fromMs, durationSec, DataModule.serverTz)
        currentCoroutineContext().ensureActive()
        return url
    }

    fun onPlaybackState(state: ArchivePlaybackController.State) {
        currentPositionInMs = state.positionMs
        playbackState.value = state
        if (playState.value != state.playing) playState.value = state.playing
        showVideoLoader(state.loading)
    }

    private fun tryToDownload(context: Context) {
        mCurrentSelection?.run {
            val id = fragmentIdToDownload
            viewModelScope.withProgress {
                id?.let {
                    cctvInteractor.recDownload(it)?.let { link ->
                        downloadFile(link, context)
                    } ?: run {
                        alertEvent.postValue(Event(dialogPrepareVideo))
                    }
                } ?: run {
                    cctvInteractor.recPrepare(chosenCamera.id, from, to)?.let { prepId ->
                        fragmentIdToDownload = prepId
                        alertEvent.postValue(Event(dialogPrepareVideo))
                    }
                }
            }
        }
    }

    fun savePlayerState(ms: Long) {
        this.currentPositionInMs = ms
    }

    private fun downloadFile(link: String, context: Context) {
        Timber.d("Downloading prepared CCTV recording")
        val fileName = Regex(pattern = "[^/]+\$").find(link)
        fileName?.value?.let { name ->
            viewModelScope.withProgress(context = Dispatchers.IO) {
                val path = context.getExternalFilesDir(DIRECTORY_DOWNLOADS)
                URL(link).openStream().use { input ->
                    val file = File("$path/$name")
                    FileOutputStream(file).use { output ->
                        input.copyTo(output)
                        val share = Intent(Intent.ACTION_SEND)
                        val extension =
                            Regex(pattern = "\\.([0-9a-z]+)\$").find(name)?.groupValues?.get(1)
                        if (extension != null) {
                            share.type =
                                MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                        }
                        share.putExtra(
                            Intent.EXTRA_STREAM,
                            Uri.parse(file.path)
                        )
                        context.startActivity(Intent.createChooser(share, ""))
                    }
                }
            }
        }
    }

    fun toggleVideoPlay() {
        val current = playState.value ?: false
        play(!current)
    }

    fun stopVideoPlay() {
        play(false)
    }

    fun changeSpeed(offset: Double) {
        val value = (playSpeed.value ?: 1.0) * offset
        playSpeed.value = value.clamp(0.25, 16.0)
    }

    fun showVideoLoader(visible: Boolean) {
        if (videoLoaderVisibility == visible) return
        videoLoaderVisibility = visible
        if (uiMode.value == UiMode.Play) {
            videoLoaderVisible.postValue(Event(visible))
        }
    }

    fun changeUIMode(mode: UiMode) {
        Timber.tag("CCTVArchivePreview").d(
            "changeUIMode from=%s to=%s currentPositionMs=%s playerInterval=%s serverTz=%s",
            uiMode.value, mode, currentPositionInMs,
            if (::mCurrentPlayerInterval.isInitialized) mCurrentPlayerInterval else null,
            DataModule.serverTz
        )
        uiMode.postValue(mode)
        videoLoaderVisible.postValue(Event(mode == UiMode.Play && videoLoaderVisibility))
        stopVideoPlay()
        if (mode == UiMode.Trim && ::mCurrentPlayerInterval.isInitialized) {
            val centerTime = mCurrentPlayerInterval.from.plusSeconds(currentPositionInMs / 1000)
            val newInterval = getTrimInterval(centerTime)
            changeTrimmerInterval(newInterval, true)
        }
    }

    fun pressMainButton(context: Context) {
        if (uiMode.value == UiMode.Trim) {
            tryToDownload(context)
        } else {
            changeUIMode(UiMode.Trim)
        }
    }

    private fun play(boolean: Boolean) {
        playState.value = boolean
    }

    fun positionItemRecyclerViewInterval(positionItem: Int) {
        positionRecyclerViewInterval.value = positionItem
    }

    fun changePlayerInterval(interval: TimeInterval) {
        Timber.tag("CCTVArchivePreview").d(
            "changePlayerInterval mode=%s previous=%s interval=%s currentPositionMs=%s unchanged=%s",
            uiMode.value,
            if (::mCurrentPlayerInterval.isInitialized) mCurrentPlayerInterval else null,
            interval, currentPositionInMs,
            ::mCurrentPlayerInterval.isInitialized && mCurrentPlayerInterval == interval
        )
        if (::mCurrentPlayerInterval.isInitialized && mCurrentPlayerInterval == interval) return
        mCurrentPlayerInterval = interval
        currentPositionInMs = 0
        playbackState.value = ArchivePlaybackController.State(playing = playState.value == true)
        changePlayerInterval.value = PlayerIntervalChangeData(interval)

        generateMaskUrls(interval, false)
        downloadThumbAt(0.0, interval)
    }

    private fun changeTrimmerInterval(interval: TimeInterval, reset: Boolean) {
        Timber.tag("CCTVArchivePreview").d(
            "changeTrimmerInterval mode=%s interval=%s reset=%s currentPositionMs=%s",
            uiMode.value, interval, reset, currentPositionInMs
        )
        changeTrimInterval.postValue(Event(TrimmerIntervalChangeData(interval, reset)))
        generateMaskUrls(interval, true)
        downloadThumbAt(0.0, interval)
    }

    private fun checkLimit(interval: TimeInterval): Boolean {
        if (availableRanges.isEmpty()) return false
        return interval.from >= availableRanges[0].startDate && interval.to <= availableRanges.last().endDate
    }

    fun changeTrimmerIntervalTo(seconds: Int, interval: TimeInterval) {
        val newInterval = interval.offsetInterval(seconds.toLong())
        if (checkLimit(newInterval)) {
            changeTrimmerInterval(newInterval, false)
        } else {
            shiftPickerPosition.postValue(Event(seconds * 1000L))
        }
    }

    fun downloadThumbAt(per: Double, interval: TimeInterval) {
        Timber.tag("CCTVArchivePreview").d(
            "downloadThumbAt request mode=%s per=%s interval=%s serverTz=%s",
            uiMode.value, per, interval, DataModule.serverTz
        )
        thumbDebounce.doBlocking(per) { progress ->
            val time = interval.getTimeAtProgress(progress)
            val timestampMs = ZonedDateTime.of(time, ZoneId.of(DataModule.serverTz)).toInstant().toEpochMilli()
            val preview = CCTVPreview(chosenCamera, timestampMs, DataModule.serverTz)
            trimmerPreviewUrl.postValue(preview)
            Timber.tag("CCTVArchivePreview").d(
                "downloadThumbAt publish(postValue) mode=%s timestampMs=%s keyPrefix=%s interval=%s progress=%s localTime=%s serverTz=%s inAvailableRanges=%s",
                uiMode.value, timestampMs, preview.cacheKey.take(12), interval, progress,
                time, DataModule.serverTz,
                availableRanges.any { time >= it.startDate && time <= it.endDate }
            )
        }
    }

    private fun generateMaskUrls(time: TimeInterval, trimMode: Boolean) {
        val range = getThumbnailRange(time, 5)
        val urls = range.mapIndexed { index, localTime ->
            val timestampMs = ZonedDateTime.of(localTime, ZoneId.of(DataModule.serverTz)).toInstant().toEpochMilli()
            val preview = CCTVPreview(chosenCamera, timestampMs, DataModule.serverTz)
            Timber.tag("CCTVArchivePreview").d(
                "generateMaskUrls mode=%s uiMode=%s index=%s keyPrefix=%s timestampMs=%s localTime=%s serverTz=%s inAvailableRanges=%s interval=%s",
                if (trimMode) UiMode.Trim else UiMode.Play, uiMode.value, index,
                preview.cacheKey.take(12), timestampMs, localTime, DataModule.serverTz,
                availableRanges.any { localTime >= it.startDate && localTime <= it.endDate }, time
            )
            preview
        }
        if (trimMode) {
            trimmerMaskUrls.postValue(urls)
        } else {
            playerMaskUrls.postValue(urls)
        }
    }

    private fun getThumbnailRange(time: TimeInterval, num: Int): ArrayList<LocalDateTime> {
        val arr = arrayListOf<LocalDateTime>()
        (0 until num).forEach {
            arr.add(time.getTimeAtProgress(it.toDouble() / num))
        }
        return arr
    }

    data class PlayerIntervalChangeData(val interval: TimeInterval)

    data class TrimmerIntervalChangeData(
        val interval: TimeInterval,
        val reset: Boolean
    )

    class Debounce<T> {
        private var data: T? = null
        private val handler: Handler = Handler(Looper.getMainLooper())
        private var block: Boolean = false
        private var pending: Boolean = false

        fun doBlocking(data: T, listener: (T) -> Unit) {
            this.data = data
            if (!block) {
                listener(data)
                scheduleTask(listener)
                block = true
            } else {
                pending = true
            }
        }

        private fun scheduleTask(listener: (T) -> Unit) {
            handler.postDelayed({
                block = false
                if (pending) {
                    pending = false
                    data?.let { listener(it) }
                }
            }, 500)
        }
    }

    fun saveCurrentSelection(timeInterval: TimeInterval) {
        mCurrentSelection = timeInterval
    }

    fun setAvailableRanges(ranges: List<AvailableRange>) {
        Timber.tag("CCTVArchivePreview").d(
            "setAvailableRanges previousCount=%s count=%s serverTz=%s",
            availableRanges.size, ranges.size, DataModule.serverTz
        )
        ranges.forEachIndexed { index, range ->
            Timber.tag("CCTVArchivePreview").d(
                "setAvailableRanges index=%s fromEpochSec=%s durationSec=%s start=%s end=%s",
                index, range.from, range.duration, range.startDate, range.endDate
            )
        }
        availableRanges = ranges.toMutableList()
    }

    private fun getTrimInterval(centerTime: LocalDateTime): TimeInterval {
        var newFrom = centerTime.plusSeconds(-TimeInterval.TIME_OFFSET)
        var newTo = centerTime.plusSeconds(TimeInterval.TIME_OFFSET)
        if (availableRanges.isNotEmpty()) {
            if (newFrom < availableRanges[0].startDate) {
                newFrom = availableRanges[0].startDate
                newTo = newFrom.plusSeconds(TimeInterval.TIME_OFFSET * 2)
            } else if (newTo > availableRanges.last().endDate) {
                newTo = availableRanges.last().endDate
                newFrom = newTo.plusSeconds(-TimeInterval.TIME_OFFSET * 2)
            }
        }
        return TimeInterval(newFrom, newTo, DataModule.serverTz)
    }

    companion object {
        const val dialogPrepareVideo: Int = 1
        const val SEEK_STEP = 15_000L
    }

    enum class UiMode {
        Trim, Play
    }
}