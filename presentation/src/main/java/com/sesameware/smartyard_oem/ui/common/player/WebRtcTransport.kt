package com.sesameware.smartyard_oem.ui.common.player

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.SystemClock
import android.view.View
import com.sesameware.data.player.log.PlayerLogger
import com.sesameware.data.repository.WebRtcMediaTrack
import com.sesameware.domain.interactors.WebRtcStreamingInteractor
import com.sesameware.domain.interfaces.WebRtcState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.AudioTrack
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

class WebRtcTransport(
    private val context: Context,
    private val rootEglBase: EglBase,
    private val webRtcInteractor: WebRtcStreamingInteractor
) {
    companion object {
        private const val CONNECT_TIMEOUT_MS = 8000L
        private const val FIRST_FRAME_TIMEOUT_MS = 8000L
    }

    private var renderer: SurfaceViewRenderer? = null
    private var isRendererInitialized = false
    private var isTracksAttached = false
    private var firstFrameRendered = false
    private var videoTrack: VideoTrack? = null
    private var audioTrack: AudioTrack? = null
    private var frameListener: EglRenderer.FrameListener? = null
    private var attemptId = 0L

    val hasFirstFrame: Boolean get() = firstFrameRendered

    fun initRenderer(surfaceView: SurfaceViewRenderer, onAspectRatio: (Float) -> Unit) {
        release()
        renderer = surfaceView
        surfaceView.run {
            visibility = View.VISIBLE
            alpha = 0f
            setEnableHardwareScaler(true)
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            init(rootEglBase.eglBaseContext, object : RendererCommon.RendererEvents {
                override fun onFirstFrameRendered() {
                    PlayerLogger.d("[WRTC-MEDIA] Renderer received its first frame since init")
                }

                override fun onFrameResolutionChanged(vw: Int, vh: Int, rotation: Int) {
                    post {
                        if (!isRendererInitialized) return@post
                        val isPortrait = rotation == 90 || rotation == 270
                        val w = if (isPortrait) vh else vw
                        val h = if (isPortrait) vw else vh
                        if (w > 0 && h > 0) onAspectRatio(w.toFloat() / h.toFloat())
                    }
                }
            })
            isRendererInitialized = true
            PlayerLogger.i("[WRTC-RENDER] Initialized ${rendererState()}")
        }
    }

    fun start(whepUrl: String): Flow<TransportEvent> = callbackFlow {
        val currentAttempt = ++attemptId
        PlayerLogger.i("[WRTC-RENDER] Start attempt=$currentAttempt ${rendererState()}")
        val startupResolved = AtomicBoolean(false)
        var terminalSent = false

        fun scheduleTimeout(delayMs: Long, reason: String): Job = launch {
            delay(delayMs.milliseconds)
            if (isActive && currentAttempt == attemptId &&
                startupResolved.compareAndSet(false, true)
            ) {
                PlayerLogger.w(
                    "[FLOW] WebRTC timeout ($reason) attempt=$currentAttempt " +
                        "tracksAttached=$isTracksAttached videoPresent=${videoTrack != null} " +
                        rendererState()
                )
                terminalSent = true
                detachTracks()
                trySend(TransportEvent.FatalFallback(reason = reason))
            }
        }

        var timeoutJob: Job? = scheduleTimeout(CONNECT_TIMEOUT_MS, "CONNECT_TIMEOUT")

        val collectorJob = launch {
            webRtcInteractor.playStream(whepUrl)
                .transformWhile { state ->
                    emit(state)
                    state !is WebRtcState.Fatal && state !is WebRtcState.Terminal
                }
                .catch { e ->
                    if (e is CancellationException) throw e
                    startupResolved.set(true)
                    timeoutJob?.cancel()
                    terminalSent = true
                    detachTracks()
                    trySend(
                        TransportEvent.RecoverableError(
                            (e as? Exception) ?: IllegalStateException("WebRTC stream error", e)
                        )
                    )
                }
                .onCompletion { cause ->
                    if (cause == null && !terminalSent && this@launch.isActive && currentAttempt == attemptId) {
                        startupResolved.set(true)
                        timeoutJob?.cancel()
                        detachTracks()
                        trySend(
                            TransportEvent.RecoverableError(
                                IllegalStateException("WebRTC stream completed unexpectedly")
                            )
                        )
                    }
                }
                .collect { state ->
                    when (state) {
                        is WebRtcState.Connected -> {
                            val video = (state.videoTrack as? WebRtcMediaTrack)?.rtcTrack as? VideoTrack
                            val audio = (state.audioTrack as? WebRtcMediaTrack)?.rtcTrack as? AudioTrack
                            if (video == null || renderer == null || !isRendererInitialized) {
                                if (startupResolved.compareAndSet(false, true)) {
                                    timeoutJob?.cancel()
                                    terminalSent = true
                                    detachTracks()
                                    val reason = if (video == null) "NO_VIDEO_TRACK" else "RENDERER_NOT_READY"
                                    trySend(TransportEvent.FatalFallback(reason = reason))
                                }
                                return@collect
                            }
                            attachTracks(
                                video = video,
                                audio = audio,
                                currentAttempt = currentAttempt,
                                startupResolved = startupResolved,
                                onFirstFrame = {
                                    timeoutJob?.cancel()
                                    trySend(TransportEvent.FirstFrameRendered)
                                },
                                onAudioAvailable = { available ->
                                    trySend(TransportEvent.AudioAvailabilityChanged(available))
                                }
                            )
                            timeoutJob?.cancel()
                            timeoutJob = scheduleTimeout(FIRST_FRAME_TIMEOUT_MS, "FIRST_FRAME_TIMEOUT")
                        }
                        is WebRtcState.Terminal -> {
                            startupResolved.set(true)
                            timeoutJob?.cancel()
                            terminalSent = true
                            detachTracks()
                            trySend(TransportEvent.Terminal(state.type))
                        }
                        is WebRtcState.Fatal -> {
                            startupResolved.set(true)
                            timeoutJob?.cancel()
                            terminalSent = true
                            detachTracks()
                            trySend(TransportEvent.FatalFallback(reason = state.reason.name))
                        }
                        is WebRtcState.Disconnected, is WebRtcState.Error -> {
                            startupResolved.set(true)
                            timeoutJob?.cancel()
                            terminalSent = true
                            detachTracks()
                            trySend(
                                TransportEvent.RecoverableError(
                                    IllegalStateException("WebRTC state: $state")
                                )
                            )
                        }
                        else -> Unit
                    }
                }
        }

        awaitClose {
            startupResolved.set(true)
            timeoutJob?.cancel()
            collectorJob.cancel()
            if (currentAttempt == attemptId) {
                ++attemptId
                detachTracks()
            }
        }
    }

    private fun attachTracks(
        video: VideoTrack?,
        audio: AudioTrack?,
        currentAttempt: Long,
        startupResolved: AtomicBoolean,
        onFirstFrame: () -> Unit,
        onAudioAvailable: (Boolean) -> Unit
    ) {
        val view = renderer
        PlayerLogger.i(
            "[WRTC-RENDER] Attach attempt=$currentAttempt videoPresent=${video != null}" +
                " audioPresent=${audio != null} tracksAttached=$isTracksAttached ${rendererState()}"
        )
        if (view == null || !isRendererInitialized || isTracksAttached) {
            PlayerLogger.w("[WRTC-RENDER] Track attachment skipped attempt=$currentAttempt")
            return
        }

        val attachedAtMs = SystemClock.elapsedRealtime()
        videoTrack = video
        audioTrack = audio
        firstFrameRendered = false
        isTracksAttached = true

        view.disableFpsReduction()
        frameListener?.let { runCatching { view.removeFrameListener(it) } }

        val listener = object : EglRenderer.FrameListener {
            override fun onFrame(bitmap: Bitmap?) {
                // Claim the frame before posting to main, where a queued timeout may run first.
                if (!startupResolved.compareAndSet(false, true)) return
                val renderedAtMs = SystemClock.elapsedRealtime()
                view.post {
                    if (currentAttempt != attemptId || !isTracksAttached || firstFrameRendered) return@post
                    runCatching { view.removeFrameListener(this) }
                    frameListener = null
                    firstFrameRendered = true
                    PlayerLogger.d(
                        "[WRTC-MEDIA] First frame rendered attachToRenderMs=${renderedAtMs - attachedAtMs}"
                    )
                    onFirstFrame()
                }
            }
        }
        frameListener = listener
        view.addFrameListener(listener, 0f)

        runCatching { videoTrack?.setEnabled(true) }
            .onFailure { PlayerLogger.e(it, "[WRTC-RENDER] Enabling video track failed") }
        runCatching { videoTrack?.addSink(view) }
            .onSuccess { PlayerLogger.i("[WRTC-RENDER] addSink completed videoPresent=${videoTrack != null}") }
            .onFailure { PlayerLogger.e(it, "[WRTC-RENDER] addSink failed") }
        onAudioAvailable(audioTrack != null)
    }

    fun setMuted(muted: Boolean) {
        runCatching {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager?.mode != AudioManager.MODE_NORMAL) {
                audioManager?.mode = AudioManager.MODE_NORMAL
            }
        }
        runCatching { audioTrack?.setEnabled(!muted) }
    }

    fun awaitFrame(ready: () -> Unit): () -> Unit {
        val view = renderer ?: return {}
        if (!isRendererInitialized) return {}
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var callback: (() -> Unit)? = ready
        val listener = EglRenderer.FrameListener {
            main.post { callback?.invoke() }
        }
        view.addFrameListener(listener, 0f)
        return {
            callback = null
            main.removeCallbacksAndMessages(null)
            runCatching { view.removeFrameListener(listener) }
        }
    }

    fun detachTracks() {
        val view = renderer
        view?.alpha = 0f

        frameListener?.let {
            if (view != null) runCatching { view.removeFrameListener(it) }
            frameListener = null
        }
        videoTrack?.let {
            if (view != null) runCatching { it.removeSink(view) }
            runCatching { it.setEnabled(false) }
        }
        audioTrack?.let { runCatching { it.setEnabled(false) } }

        videoTrack = null
        audioTrack = null
        isTracksAttached = false
        firstFrameRendered = false

        if (isRendererInitialized && view != null) {
            runCatching { view.clearImage() }
        }
    }

    private fun rendererState(): String {
        val view = renderer
        return "initialized=$isRendererInitialized rendererPresent=${view != null}" +
            " attached=${view?.isAttachedToWindow} visibility=${view?.visibility}" +
            " alpha=${view?.alpha} size=${view?.width}x${view?.height}" +
            " surfaceValid=${view?.holder?.surface?.isValid}"
    }

    fun release() {
        PlayerLogger.i("[WRTC-RENDER] Release attempt=$attemptId ${rendererState()}")
        ++attemptId
        renderer?.visibility = View.GONE
        if (!isRendererInitialized) {
            renderer = null
            return
        }
        detachTracks()
        isRendererInitialized = false
        PlayerLogger.i("[FLOW] Releasing WebRTC EGL renderer")
        runCatching { renderer?.release() }
        renderer = null
    }
}