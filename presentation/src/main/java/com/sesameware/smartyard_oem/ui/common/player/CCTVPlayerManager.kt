package com.sesameware.smartyard_oem.ui.common.player

import android.content.Context
import android.view.SurfaceView
import android.view.View
import androidx.core.net.toUri
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sesameware.data.prefs.PreferenceStorage
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.interactors.WebRtcStreamingInteractor
import com.sesameware.domain.interfaces.NetworkMonitor
import com.sesameware.domain.interfaces.PlayerLogRepository
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.TouchInterceptorZoomLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.webrtc.EglBase

class CCTVPlayerManager(
    private val context: Context,
    private val rootEglBase: EglBase,
    private val webRtcInteractor: WebRtcStreamingInteractor,
    private val networkMonitor: NetworkMonitor,
    private val playerLogRepository: PlayerLogRepository,
    private val cctvInteractor: CCTVInteractor,
    private val preferenceStorage: PreferenceStorage
) : DefaultLifecycleObserver {

    private val mediaSourceFactory = FallbackMediaSourceFactory()
    private val logController = PlayerLogController(playerLogRepository)

    private var lifecycleOwner: LifecycleOwner? = null
    private var playerView: CCTVPlayerView? = null
    private var playerLogButton: View? = null

    private var webRtcTransport: WebRtcTransport? = null
    private var hlsTransport: HlsTransport? = null
    private var coordinator: StreamPlaybackCoordinator? = null
    private var uiRenderer: CCTVPlayerUiRenderer? = null
    private var renderJob: Job? = null

    private var onMuteChangedListener: ((Boolean) -> Unit)? = null
    private var onErrorListener: ((Exception) -> Unit)? = null

    val isMuted: Boolean
        get() = coordinator?.isMuted ?: true

    fun setOnMuteChangedListener(listener: ((Boolean) -> Unit)?) {
        onMuteChangedListener = listener
        coordinator?.setOnMuteChangedListener(listener)
    }

    fun setOnErrorListener(listener: ((Exception) -> Unit)?) {
        onErrorListener = listener
        coordinator?.setOnErrorListener(listener)
    }

    fun setMuted(muted: Boolean) {
        coordinator?.setMuted(muted)
    }

    fun fullscreenSurface(view: CCTVPlayerView): SurfaceView? {
        if (view !== playerView) return null
        val coord = coordinator ?: return null
        return if (coord.activeTransport() == ActiveTransport.WEBRTC && webRtcTransport?.hasFirstFrame == true) {
            view.binding.webRtcView
        } else {
            hlsTransport?.videoSurfaceView() as? SurfaceView
        }
    }

    fun awaitFullscreenFrame(ready: () -> Unit): () -> Unit {
        val coord = coordinator ?: return {}
        return if (coord.activeTransport() == ActiveTransport.WEBRTC) {
            webRtcTransport?.awaitFrame(ready) ?: {}
        } else {
            hlsTransport?.awaitFrame(ready) ?: {}
        }
    }

    fun attach(
        lifecycleOwner: LifecycleOwner,
        playerView: CCTVPlayerView,
        config: StreamSourceConfig,
        muteButton: View,
        playerLogButton: View,
        progressBar: View,
        noStream: View,
        zoomLayout: TouchInterceptorZoomLayout,
        fragmentManager: FragmentManager,
        playerLogContainerId: Int
    ) {
        detach()

        this.lifecycleOwner = lifecycleOwner
        this.playerView = playerView
        this.playerLogButton = playerLogButton
        lifecycleOwner.lifecycle.addObserver(this)

        playerView.contentDescription = null
        playerView.prepareWebRtcSurface()

        val webRtc = WebRtcTransport(context, rootEglBase, webRtcInteractor).also {
            webRtcTransport = it
        }
        val hls = HlsTransport(context, mediaSourceFactory) { this.playerView?.binding?.playerView }.also {
            hlsTransport = it
        }
        val coord = StreamPlaybackCoordinator(webRtc, hls, networkMonitor, cctvInteractor) { transport ->
            if (transport == ActiveTransport.WEBRTC) {
                playerView.prepareWebRtcSurface()
            } else {
                playerView.prepareHlsSurface()
            }
        }.apply {
            setOnMuteChangedListener(onMuteChangedListener)
            setOnErrorListener(onErrorListener)
        }.also { coordinator = it }

        val renderer = CCTVPlayerUiRenderer(
            playerView = playerView,
            progressBar = progressBar,
            noStream = noStream,
            muteButton = muteButton,
            zoomLayout = zoomLayout,
            onToggleMute = { coord.setMuted(!coord.isMuted) }
        ).also { uiRenderer = it }

        val shouldUseWebRtc = !config.requiresFreshHlsUrl &&
            config.whepUrl.isNotBlank() &&
            !StreamFallbackCache.isWhepFailed(config.whepUrl.toUri())

        if (shouldUseWebRtc) {
            playerView.prepareWebRtcSurface()
        } else {
            playerView.prepareHlsSurface()
        }

        if (shouldUseWebRtc) {
            webRtc.initRenderer(playerView.binding.webRtcView) { ratio ->
                coord.updateAspectRatio(ratio)
            }
        }

        logController.setup(playerLogButton, fragmentManager, playerLogContainerId)

        renderJob = lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                coord.uiState.collect { state -> renderer.render(state) }
            }
        }

        coord.start(lifecycleOwner, config)
    }

    override fun onStop(owner: LifecycleOwner) {
        coordinator?.onStop()
        playerView?.resetSurfaces()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        detach()
    }

    fun detach() {
        renderJob?.cancel()
        renderJob = null

        coordinator?.stop()
        coordinator = null
        webRtcTransport = null
        hlsTransport = null

        uiRenderer?.clear()
        uiRenderer = null

        logController.clear(playerLogButton)
        playerLogButton = null

        playerView?.binding?.playerView?.player = null
        playerView = null

        lifecycleOwner?.lifecycle?.removeObserver(this)
        lifecycleOwner = null
    }
}