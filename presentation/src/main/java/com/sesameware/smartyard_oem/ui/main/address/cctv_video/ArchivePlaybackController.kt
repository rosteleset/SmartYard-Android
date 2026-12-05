package com.sesameware.smartyard_oem.ui.main.address.cctv_video

import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.sesameware.data.player.log.PlayerLogger
import com.sesameware.smartyard_oem.ui.common.player.DefaultCCTVPlayer
import com.sesameware.smartyard_oem.ui.common.player.FallbackMediaSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException

/** Archive-only transport policy. All timestamps are epoch milliseconds; UI positions are offsets. */
class ArchivePlaybackController(
    private val scope: CoroutineScope,
    private val resolve: suspend (fromMs: Long, durationSec: Long) -> String,
    private val publish: (State) -> Unit,
    private val reportError: (Throwable) -> Unit,
    initialState: State = State(),
    private val requiresFreshHlsUrl: Boolean = false
) {
    enum class SeekMode { LOCAL, REOPEN_STREAM }
    data class Segment(val fromMs: Long, val toMs: Long)
    data class State(
        val positionMs: Long = 0,
        val playing: Boolean = false,
        val loading: Boolean = false,
        val completed: Boolean = false
    )

    private var state = initialState.copy(playing = false, loading = false)
    private var player: DefaultCCTVPlayer? = null
    private var startMs = 0L
    private var endMs = 0L
    private var segments = emptyList<Segment>()
    private var mode = SeekMode.LOCAL
    private var segmentIndex = -1
    private var sourceAnchorMs = 0L
    private var lastTimelinePosition = 0L
    private var sourceLoaded = false
    private var opening = false
    private var operation: Job? = null
    private var ticker: Job? = null
    private var bufferingWatchdog: Job? = null
    private var generation = 0L
    private var retryCount = 0
    private var retryProgressMs = 0L
    private var speed = 1f
    private val mediaSources = FallbackMediaSourceFactory()

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
        ) {
            if (!sourceLoaded || opening || reason == Player.DISCONTINUITY_REASON_SEEK) return
            // A sliding HLS window may reset its local clock. Keep the archive clock continuous.
            val archiveTime = sourceAnchorMs + oldPosition.positionMs
            sourceAnchorMs = archiveTime - newPosition.positionMs
            lastTimelinePosition = newPosition.positionMs
        }
    }

    fun select(fromMs: Long, toMs: Long, ranges: List<Segment>, seekMode: SeekMode, restored: State) {
        if (startMs == fromMs && endMs == toMs && segments == ranges && mode == seekMode) return
        cancelOperation()
        sourceLoaded = false
        player?.stop()
        startMs = fromMs
        endMs = toMs
        segments = ranges
        mode = seekMode
        sourceLoaded = false
        retryCount = 0
        state = restored.copy(playing = state.playing, loading = false)
        emit()
        if (player != null && !state.completed) openAt(startMs + state.positionMs)
    }

    fun attach(value: DefaultCCTVPlayer) {
        player = value
        value.getPlayer()?.addListener(listener)
        value.setPlaybackSpeed(speed)
        if (segments.isNotEmpty() && !state.completed) openAt(startMs + state.positionMs)
        ticker = scope.launch {
            while (true) {
                delay(200)
                samplePosition()
            }
        }
    }

    /** Called before the Fragment releases its player. Re-entry is always paused. */
    fun detach() {
        samplePosition()
        cancelOperation()
        ticker?.cancel()
        ticker = null
        player?.getPlayer()?.removeListener(listener)
        player?.pause()
        player = null
        sourceLoaded = false
        state = state.copy(playing = false, loading = false)
        emit()
    }

    fun setPlaying(playing: Boolean) {
        if (state.playing == playing) return
        state = state.copy(playing = playing)
        if (playing && (state.completed || !sourceLoaded && !opening)) {
            state = state.copy(completed = false)
            retryCount = 0
            openAt(startMs + state.positionMs)
        } else {
            player?.playWhenReady = playing && sourceLoaded && !opening
        }
        emit()
    }

    fun setSpeed(value: Float) {
        speed = value.coerceIn(0.25f, 16f)
        player?.setPlaybackSpeed(speed)
    }

    fun seek(positionMs: Long) {
        val target = normalize(startMs + positionMs.coerceIn(0, (endMs - startMs).coerceAtLeast(0)))
        if (target == null) { complete(); return }
        val index = segments.indexOfFirst { target >= it.fromMs && target < it.toMs }
        retryCount = 0
        state = state.copy(positionMs = target - startMs, completed = false)
        if (mode == SeekMode.LOCAL && sourceLoaded && !opening && index == segmentIndex && target >= sourceAnchorMs) {
            cancelOperation()
            lastTimelinePosition = (target - sourceAnchorMs).coerceAtLeast(0)
            state = state.copy(loading = true)
            player?.seekTo(lastTimelinePosition)
            // A ready local seek need not cause another READY callback.
            if (player?.isReady() == true) state = state.copy(loading = false)
            emit()
        } else openAt(target)
    }

    fun onBuffering() {
        if (!sourceLoaded || opening || bufferingWatchdog?.isActive == true) return
        val version = generation
        bufferingWatchdog = scope.launch {
            delay(20_000)
            if (version == generation && state.playing) {
                samplePosition(checkBoundary = false)
                recover(IOException("Archive buffering timed out"))
            }
        }
    }

    fun onReady() {
        if (!sourceLoaded) return
        bufferingWatchdog?.cancel()
        bufferingWatchdog = null
        opening = false
        player?.setPlaybackSpeed(speed)
        player?.playWhenReady = state.playing
        state = state.copy(loading = false)
        emit()
    }

    fun onEnded() {
        if (!sourceLoaded || opening) return
        samplePosition(checkBoundary = false)
        val range = segments.getOrNull(segmentIndex) ?: return
        val exo = player?.getPlayer()
        val duration = player?.mediaDuration() ?: C.TIME_UNSET
        val exhausted = duration > 0 && (player?.currentPosition() ?: 0) >= duration - 1000 &&
            exo?.isCurrentMediaItemDynamic == false &&
            kotlin.math.abs(sourceAnchorMs + duration - range.toMs) <= 2000
        if (startMs + state.positionMs >= range.toMs - 1500 || exhausted) advance()
        else recover(IOException("Archive stream ended before the requested boundary"))
    }

    fun onError(error: Exception) {
        if (!sourceLoaded) return
        samplePosition(checkBoundary = false)
        if (isRecoverable(error)) recover(error) else fail(error)
    }

    private fun isRecoverable(error: Throwable): Boolean {
        if (error is com.sesameware.domain.model.response.CCTVMediaFailure && error.permanent) return false
        return generateSequence(error) { it.cause }.any { it is IOException } ||
            error is PlaybackException && (error.errorCode in 2000..2999 ||
                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW)
    }

    private fun normalize(timeMs: Long): Long? = segments.firstOrNull { it.toMs > timeMs }
        ?.let { maxOf(timeMs, it.fromMs) }

    private fun samplePosition(checkBoundary: Boolean = true) {
        if (!sourceLoaded || opening) return
        val raw = player?.currentPosition()?.coerceAtLeast(0) ?: return
        if (raw < lastTimelinePosition) sourceAnchorMs += lastTimelinePosition - raw
        lastTimelinePosition = raw
        val time = sourceAnchorMs + raw
        state = state.copy(positionMs = (time - startMs).coerceIn(0, (endMs - startMs).coerceAtLeast(0)))
        if (time - retryProgressMs >= 10_000) retryCount = 0
        if (checkBoundary && time >= (segments.getOrNull(segmentIndex)?.toMs ?: endMs)) advance()
        else emit()
    }

    private fun advance() {
        val next = segments.getOrNull(segmentIndex + 1)
        if (next == null) complete() else {
            retryCount = 0
            openAt(next.fromMs)
        }
    }

    private fun openAt(timeMs: Long, retryDelayMs: Long = 0) {
        cancelOperation()
        val target = normalize(timeMs) ?: run { complete(); return }
        state = state.copy(positionMs = target - startMs, loading = player != null, completed = false)
        if (player == null) { emit(); return }
        segmentIndex = segments.indexOfFirst { target >= it.fromMs && target < it.toMs }
        val range = segments[segmentIndex]
        sourceLoaded = false
        opening = true
        player?.pause()
        player?.stop()
        emit()
        val version = generation
        operation = scope.launch {
            try {
                delay(retryDelayMs)
                val sourceStart = if (mode == SeekMode.REOPEN_STREAM) target / 1000 * 1000 else range.fromMs
                val url = withTimeout(20_000) {
                    resolve(sourceStart, ((range.toMs - sourceStart + 999) / 1000).coerceAtLeast(1))
                }
                coroutineContext.ensureActive()
                if (version != generation) return@launch
                require(url.isNotBlank()) { "Empty archive HLS URL" }
                sourceAnchorMs = sourceStart
                lastTimelinePosition = target - sourceStart
                sourceLoaded = true
                PlayerLogger.i("[ARCHIVE] Open at $target; mode=$mode; retry=$retryCount")
                // Explicit HLS, including extensionless URLs returned by archive servers.
                player?.setMediaSource(mediaSources.createSource(url, url, oneUseInitialUrl = requiresFreshHlsUrl), enableSound = true)
                player?.seekTo(lastTimelinePosition)
                player?.prepare()
                player?.setPlaybackSpeed(speed)
                // Also bound preparation/buffering when no player error is delivered.
                delay(20_000)
                if (opening) recover(IOException("Archive preparation timed out"))
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                coroutineContext.ensureActive()
                if (version == generation) recover(IOException("Archive resolution timed out", e))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (version == generation) {
                    if (isRecoverable(e)) recover(e) else fail(e)
                }
            }
        }
    }

    private fun recover(error: Throwable) {
        if (retryCount >= 3) { fail(error); return }
        retryCount++
        retryProgressMs = startMs + state.positionMs
        PlayerLogger.i("[ARCHIVE] Delayed recovery $retryCount/3 at $retryProgressMs")
        openAt(retryProgressMs, retryCount * 1500L)
    }

    private fun fail(error: Throwable) {
        cancelOperation()
        sourceLoaded = false
        player?.pause()
        player?.stop()
        state = state.copy(playing = false, loading = false)
        emit()
        reportError(error)
    }

    private fun complete() {
        cancelOperation()
        sourceLoaded = false
        player?.pause()
        player?.stop()
        state = State(completed = true)
        PlayerLogger.i("[ARCHIVE] Interval completed; cursor reset to start")
        emit()
    }

    private fun cancelOperation() {
        generation++
        bufferingWatchdog?.cancel()
        bufferingWatchdog = null
        operation?.cancel()
        operation = null
        opening = false
    }

    private fun emit() = publish(state)
}
