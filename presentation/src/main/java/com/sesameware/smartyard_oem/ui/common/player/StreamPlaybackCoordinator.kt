package com.sesameware.smartyard_oem.ui.common.player

import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sesameware.data.player.log.PlayerLogger
import com.sesameware.domain.interactors.CCTVInteractor
import com.sesameware.domain.interfaces.HlsManifestAvailability
import com.sesameware.domain.interfaces.NetworkMonitor
import com.sesameware.domain.interfaces.TerminalType
import com.sesameware.domain.model.NetworkStatus
import com.sesameware.domain.model.response.CCTVMediaFailure
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds

class StreamPlaybackCoordinator(
    private val webRtcTransport: WebRtcTransport,
    private val hlsTransport: HlsTransport,
    private val networkMonitor: NetworkMonitor,
    private val cctvInteractor: CCTVInteractor,
    private val onTransportSelected: (ActiveTransport) -> Unit
) {
    private enum class Stage { WEBRTC, LL_HLS, HLS, FRESH_HLS }

    private val _uiState = MutableStateFlow<PlayerUiState>(PlayerUiState.Loading())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    var isMuted: Boolean = true
        private set

    private var onMuteChangedListener: ((Boolean) -> Unit)? = null
    private var onErrorListener: ((Exception) -> Unit)? = null

    private var availabilityJob: Job? = null
    private var playbackJob: Job? = null

    private var stage: Stage = Stage.WEBRTC
    private var currentAspectRatio: Float = 16f / 9f
    private var audioAvailable: Boolean = false
    private var isTerminal: Boolean = false
    private var availabilityResolved: Boolean = false
    private var playbackRendered: Boolean = false

    fun setOnMuteChangedListener(listener: ((Boolean) -> Unit)?) {
        onMuteChangedListener = listener
    }

    fun setOnErrorListener(listener: ((Exception) -> Unit)?) {
        onErrorListener = listener
    }

    fun start(lifecycleOwner: LifecycleOwner, config: StreamSourceConfig) {
        availabilityJob?.cancel()
        availabilityJob = null
        playbackJob?.cancel()
        playbackJob = null
        isMuted = true
        currentAspectRatio = 16f / 9f
        audioAvailable = false
        isTerminal = false
        availabilityResolved = false
        playbackRendered = false

        stage = resolveInitialStage(config)
        _uiState.value = PlayerUiState.Loading(currentAspectRatio)

        startAvailabilityProbe(lifecycleOwner, config)
        startPlayback(lifecycleOwner, config)
    }

    fun onStop() {
        if (isTerminal) return
        audioAvailable = false
        _uiState.value = PlayerUiState.Loading(currentAspectRatio)
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
        if (stage == Stage.WEBRTC) {
            webRtcTransport.setMuted(muted)
        } else {
            hlsTransport.setMuted(muted)
        }
        val state = _uiState.value
        if (state is PlayerUiState.Playing) {
            _uiState.value = state.copy(isMuted = muted)
        }
        onMuteChangedListener?.invoke(muted)
    }

    fun activeTransport(): ActiveTransport = when (stage) {
        Stage.WEBRTC -> ActiveTransport.WEBRTC
        Stage.LL_HLS -> ActiveTransport.LL_HLS
        Stage.HLS -> ActiveTransport.HLS
        Stage.FRESH_HLS -> ActiveTransport.FRESH_HLS
    }

    fun stop() {
        availabilityJob?.cancel()
        availabilityJob = null
        playbackJob?.cancel()
        playbackJob = null
        webRtcTransport.release()
        hlsTransport.release()
    }

    private fun resolveInitialStage(cfg: StreamSourceConfig): Stage = when {
        cfg.requiresFreshHlsUrl -> Stage.FRESH_HLS
        cfg.whepUrl.isNotBlank() && !StreamFallbackCache.isWhepFailed(cfg.whepUrl.toUri()) -> Stage.WEBRTC
        else -> resolveHlsStage(cfg)
    }

    private fun resolveHlsStage(cfg: StreamSourceConfig): Stage {
        val canUseLlHls = cfg.llHlsUrl.isNotBlank() &&
                cfg.llHlsUrl != cfg.hlsUrl &&
                !StreamFallbackCache.isFailed(cfg.llHlsUrl.toUri())
        return if (canUseLlHls) Stage.LL_HLS else Stage.HLS
    }

    private fun String.toCameraName(): String {
        return this.substringBefore("/whep")
            .substringAfterLast('/')
    }

    private fun startAvailabilityProbe(owner: LifecycleOwner, cfg: StreamSourceConfig) {
        if (cfg.requiresFreshHlsUrl || cfg.hlsUrl.isBlank()) return
        val name = cfg.whepUrl.toCameraName()
        PlayerLogger.d("[CHK-HLS] probing manifest for $name")
        availabilityJob = owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (isTerminal || availabilityResolved || playbackRendered) return@repeatOnLifecycle
                networkMonitor.networkStatus.collectLatest { status ->
                    if (!status.isAvailable()) return@collectLatest
                    var attempt = 0
                    while (currentCoroutineContext().isActive && !availabilityResolved && !playbackRendered && !isTerminal) {
                        attempt++
                        PlayerLogger.i("[CHK-HLS] attempt=$attempt/3")
                        val result = cctvInteractor.checkHlsManifest(cfg.hlsUrl)
                        if (!currentCoroutineContext().isActive || playbackRendered || isTerminal || availabilityResolved) {
                            return@collectLatest
                        }
                        val retryDelayMillis = when (result) {
                            HlsManifestAvailability.AVAILABLE -> {
                                PlayerLogger.d("[CHK-HLS] manifest is AVAILABLE")
                                availabilityResolved = true
                                return@collectLatest
                            }
                            HlsManifestAvailability.UNAVAILABLE -> {
                                if (stage == Stage.HLS) {
                                    triggerTerminal(TerminalType.UNAVAILABLE)
                                }
                                return@collectLatest
                            }
                            HlsManifestAvailability.SSL_ERROR -> {
                                triggerTerminal(TerminalType.SSL)
                                return@collectLatest
                            }
                            HlsManifestAvailability.RETRYABLE -> 2000L
                            HlsManifestAvailability.EXPONENTIAL_BACKOFF -> if (attempt == 1) 500L else 1200L
                            is HlsManifestAvailability.RETRY_AFTER -> result.delayMillis.coerceAtLeast(0L)
                        }
                        if (attempt >= 3) {
                            if (stage == Stage.HLS) {
                                PlayerLogger.w("[CHK-HLS] result=UNAVAILABLE type=RETRIES_EXHAUSTED attempt=$attempt/3")
                                triggerTerminal(TerminalType.UNAVAILABLE)
                            } else {
                                PlayerLogger.w("[CHK-HLS] probe exhausted while stage=$stage; keeping fallback alive")
                            }
                            return@collectLatest
                        }
                        PlayerLogger.i("[CHK-HLS] attempt=$attempt/3 delayMillis=$retryDelayMillis")
                        delay(retryDelayMillis.milliseconds)
                    }
                }
            }
        }
    }

    private fun startPlayback(owner: LifecycleOwner, cfg: StreamSourceConfig) {
        playbackJob = owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (isTerminal) return@repeatOnLifecycle
                networkMonitor.networkStatus.collectLatest { status ->
                    if (isTerminal) return@collectLatest
                    if (!status.isAvailable()) {
                        PlayerLogger.w("[NETWORK] Network lost. Pausing stream...")
                        audioAvailable = false
                        _uiState.value = PlayerUiState.Loading(currentAspectRatio)
                        return@collectLatest
                    }
                    runPlaybackLoop(cfg)
                }
            }
        }
    }

    private suspend fun runPlaybackLoop(cfg: StreamSourceConfig) {
        var webRtcRetries = 0
        var llHlsRetries = 0
        var hlsRetries = 0
        var freshRetries = 0
        var behindLiveWindowStreak = 0

        while (currentCoroutineContext().isActive && !isTerminal) {
            audioAvailable = false
            _uiState.value = PlayerUiState.Loading(currentAspectRatio)

            when (stage) {
                Stage.WEBRTC -> {
                    onTransportSelected(ActiveTransport.WEBRTC)
                    var renderedInAttempt = false
                    var fallbackReason: TransportEvent.FatalFallback? = null
                    var lastError: Exception? = null

                    webRtcTransport.start(cfg.whepUrl)
                        .takeWhile { event ->
                            when (event) {
                                is TransportEvent.FirstFrameRendered -> {
                                    renderedInAttempt = true
                                    webRtcRetries = 0
                                    if (cfg.whepUrl.isNotBlank()) {
                                        StreamFallbackCache.markWhepSuccess(cfg.whepUrl.toUri())
                                    }
                                    onFrameRendered(ActiveTransport.WEBRTC)
                                    true
                                }
                                is TransportEvent.AspectRatioChanged -> {
                                    updateAspectRatio(event.ratio)
                                    true
                                }
                                is TransportEvent.AudioAvailabilityChanged -> {
                                    updateAudio(cfg.enableSound && event.available)
                                    true
                                }
                                is TransportEvent.Terminal -> {
                                    triggerTerminal(event.type)
                                    false
                                }
                                is TransportEvent.FatalFallback -> {
                                    fallbackReason = event
                                    false
                                }
                                is TransportEvent.RecoverableError -> {
                                    lastError = event.cause
                                    false
                                }
                                else -> true
                            }
                        }
                        .collect()

                    if (!currentCoroutineContext().isActive || isTerminal) break

                    if (fallbackReason != null) {
                        if (cfg.whepUrl.isNotBlank()) {
                            StreamFallbackCache.markWhepFailed(cfg.whepUrl.toUri())
                        }
                        PlayerLogger.w("[FLOW] WebRTC fallback to HLS: reason=${fallbackReason?.reason}")
                        webRtcTransport.release()
                        stage = resolveHlsStage(cfg)
                        continue
                    }

                    val error = lastError ?: IllegalStateException("WebRTC stream stopped unexpectedly")
                    if (!renderedInAttempt && webRtcRetries >= 2) {
                        if (cfg.whepUrl.isNotBlank()) {
                            StreamFallbackCache.markWhepFailed(cfg.whepUrl.toUri())
                        }
                        PlayerLogger.w("[FLOW] WebRTC failed 3 times without frame (${error.message}). Fallback to HLS")
                        webRtcTransport.release()
                        stage = resolveHlsStage(cfg)
                        continue
                    }
                    if (!renderedInAttempt) webRtcRetries++
                    PlayerLogger.w("[NETWORK] WebRTC error (${error.message}). Retrying ($webRtcRetries/3) in 2s...")
                    delay(2000.milliseconds)
                }

                Stage.LL_HLS -> {
                    webRtcTransport.release()
                    val outcome = runHlsAttempt(
                        url = cfg.llHlsUrl,
                        transport = ActiveTransport.LL_HLS,
                        enableSound = cfg.enableSound,
                        oneUseInitialUrl = false,
                        onStable = {
                            llHlsRetries = 0
                            behindLiveWindowStreak = 0
                            if (cfg.llHlsUrl.isNotBlank()) {
                                StreamFallbackCache.markSuccess(cfg.llHlsUrl.toUri())
                            }
                        }
                    )

                    if (!currentCoroutineContext().isActive || isTerminal) break
                    when (outcome) {
                        HlsOutcome.StartupTimeout -> {
                            if (cfg.llHlsUrl.isNotBlank()) {
                                StreamFallbackCache.markFailed(cfg.llHlsUrl.toUri())
                            }
                            PlayerLogger.w("[LL-HLS] Startup timeout. Immediate fallback to HLS")
                            hlsRetries = 0
                            behindLiveWindowStreak = 0
                            stage = Stage.HLS
                        }
                        is HlsOutcome.ProtocolUnsupported -> {
                            if (cfg.llHlsUrl.isNotBlank()) {
                                StreamFallbackCache.markFailed(cfg.llHlsUrl.toUri())
                            }
                            onErrorListener?.invoke(outcome.cause)
                            PlayerLogger.w("[(LL)HLS] Protocol unsupported (${outcome.cause}). Immediate fallback to HLS")
                            hlsRetries = 0
                            behindLiveWindowStreak = 0
                            stage = Stage.HLS
                        }
                        is HlsOutcome.Recoverable -> {
                            onErrorListener?.invoke(outcome.cause)
                            if (outcome.isBehindLiveWindow && behindLiveWindowStreak < 2) {
                                behindLiveWindowStreak++
                                PlayerLogger.w("[LL-HLS] Behind live window ($behindLiveWindowStreak/2). Recovering...")
                            } else if (llHlsRetries < 1) {
                                llHlsRetries++
                                PlayerLogger.w("[(LL)HLS] Retry attempt $llHlsRetries/1...")
                                delay(500L)
                            } else {
                                if (!currentCoroutineContext().isActive || isTerminal) break
                                if (cfg.llHlsUrl.isNotBlank()) {
                                    StreamFallbackCache.markFailed(cfg.llHlsUrl.toUri())
                                }
                                PlayerLogger.w("[(LL)HLS] LL-HLS failed. Falling back to standard HLS...")
                                hlsRetries = 0
                                behindLiveWindowStreak = 0
                                stage = Stage.HLS
                                delay(500L)
                            }
                        }
                        HlsOutcome.Completed -> break
                    }
                }

                Stage.HLS -> {
                    webRtcTransport.release()
                    if (cfg.hlsUrl.isBlank()) {
                        PlayerLogger.e(message = "[HLS] HLS URL is blank")
                        failWithNoStream()
                        break
                    }

                    val outcome = runHlsAttempt(
                        url = cfg.hlsUrl,
                        transport = ActiveTransport.HLS,
                        enableSound = cfg.enableSound,
                        oneUseInitialUrl = false,
                        onStable = {
                            hlsRetries = 0
                            behindLiveWindowStreak = 0
                        }
                    )

                    if (!currentCoroutineContext().isActive || isTerminal) break
                    when (outcome) {
                        is HlsOutcome.ProtocolUnsupported -> {
                            onErrorListener?.invoke(outcome.cause)
                            if (hlsRetries < 3) {
                                hlsRetries++
                                delay(backoffMs(hlsRetries))
                            } else {
                                failWithNoStream()
                                break
                            }
                        }
                        is HlsOutcome.Recoverable, HlsOutcome.StartupTimeout -> {
                            val recoverable = outcome as? HlsOutcome.Recoverable
                            onErrorListener?.invoke(
                                recoverable?.cause ?: IllegalStateException("HLS startup timeout")
                            )
                            if (recoverable?.isBehindLiveWindow == true && behindLiveWindowStreak < 2) {
                                behindLiveWindowStreak++
                                PlayerLogger.w("[HLS] Behind live window ($behindLiveWindowStreak/2). Recovering...")
                            } else if (hlsRetries < 3) {
                                hlsRetries++
                                PlayerLogger.w("[HLS] Standard HLS retry attempt $hlsRetries/3...")
                                delay(backoffMs(hlsRetries))
                            } else {
                                PlayerLogger.e(message = "[HLS] Fatal fail after 3 retries")
                                failWithNoStream()
                                break
                            }
                        }
                        HlsOutcome.Completed -> break
                    }
                }

                Stage.FRESH_HLS -> {
                    webRtcTransport.release()
                    val provider = cfg.sourceProvider ?: cfg.camera?.let { camera ->
                        suspend { cctvInteractor.getLiveSources(camera) }
                    }
                    if (provider == null) {
                        failWithNoStream()
                        break
                    }

                    val failure: Exception? = try {
                        val url = provider().hlsUrl
                        when (val outcome = runHlsAttempt(
                            url = url,
                            transport = ActiveTransport.FRESH_HLS,
                            enableSound = cfg.enableSound,
                            oneUseInitialUrl = true,
                            onStable = { freshRetries = 0 }
                        )) {
                            is HlsOutcome.Recoverable -> outcome.cause
                            is HlsOutcome.ProtocolUnsupported -> outcome.cause
                            HlsOutcome.StartupTimeout -> IllegalStateException("Fresh HLS startup timeout")
                            HlsOutcome.Completed -> null
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e
                    }

                    if (!currentCoroutineContext().isActive || isTerminal || failure == null) break

                    val apiFailure = failure as? CCTVMediaFailure
                    PlayerLogger.w(
                        "[HLS] Fresh session failed: stage=${apiFailure?.stage ?: "media"}, " +
                                "HTTP=${apiFailure?.status}, retry=$freshRetries/3"
                    )
                    if (apiFailure?.permanent == true) {
                        triggerTerminal(TerminalType.UNAVAILABLE)
                        break
                    }
                    if (freshRetries++ >= 3) {
                        failWithNoStream()
                        break
                    }
                    delay(backoffMs(freshRetries))
                }
            }
        }
    }

    private sealed interface HlsOutcome {
        data object Completed : HlsOutcome
        data object StartupTimeout : HlsOutcome
        data class ProtocolUnsupported(val cause: Exception) : HlsOutcome
        data class Recoverable(val cause: Exception, val isBehindLiveWindow: Boolean) : HlsOutcome
    }

    private suspend fun runHlsAttempt(
        url: String,
        transport: ActiveTransport,
        enableSound: Boolean,
        oneUseInitialUrl: Boolean,
        onStable: () -> Unit
    ): HlsOutcome {
        var outcome: HlsOutcome = HlsOutcome.Completed
        onTransportSelected(transport)
        hlsTransport.setMuted(isMuted)
        PlayerLogger.d("[FLOW] Starting transport=$transport")

        hlsTransport.start(
            url,
            enableSound,
            oneUseInitialUrl = oneUseInitialUrl,
            isLowLatency = transport == ActiveTransport.LL_HLS
        )
            .takeWhile { event ->
                when (event) {
                    is TransportEvent.FirstFrameRendered -> {
                        onFrameRendered(transport)
                        true
                    }
                    is TransportEvent.PlaybackStable -> {
                        onStable()
                        true
                    }
                    is TransportEvent.AspectRatioChanged -> {
                        updateAspectRatio(event.ratio)
                        true
                    }
                    is TransportEvent.AudioAvailabilityChanged -> {
                        updateAudio(enableSound && event.available)
                        true
                    }
                    TransportEvent.StartupTimeout -> {
                        outcome = HlsOutcome.StartupTimeout
                        false
                    }
                    is TransportEvent.ProtocolUnsupported -> {
                        outcome = HlsOutcome.ProtocolUnsupported(event.cause)
                        false
                    }
                    is TransportEvent.RecoverableError -> {
                        outcome = HlsOutcome.Recoverable(event.cause, event.isBehindLiveWindow)
                        false
                    }
                    is TransportEvent.Terminal -> {
                        triggerTerminal(event.type)
                        false
                    }
                    is TransportEvent.FatalFallback -> true
                }
            }
            .collect()

        return outcome
    }

    private fun onFrameRendered(transport: ActiveTransport) {
        playbackRendered = true
        availabilityJob?.cancel()
        _uiState.value = PlayerUiState.Playing(
            transport = transport,
            aspectRatio = currentAspectRatio,
            audioAvailable = audioAvailable,
            isMuted = isMuted
        )
    }

    internal fun updateAspectRatio(ratio: Float) {
        if (!ratio.isFinite() || ratio <= 0f) return
        currentAspectRatio = ratio
        val current = _uiState.value
        _uiState.value = when (current) {
            is PlayerUiState.Loading -> current.copy(aspectRatio = ratio)
            is PlayerUiState.Playing -> current.copy(aspectRatio = ratio)
            is PlayerUiState.NoStream -> current.copy(aspectRatio = ratio)
            is PlayerUiState.TerminalError -> current.copy(aspectRatio = ratio)
        }
    }

    private fun updateAudio(available: Boolean) {
        audioAvailable = available
        if (available) {
            if (stage == Stage.WEBRTC) webRtcTransport.setMuted(isMuted) else hlsTransport.setMuted(isMuted)
        }
        val current = _uiState.value
        if (current is PlayerUiState.Playing) {
            _uiState.value = current.copy(audioAvailable = available, isMuted = isMuted)
        }
    }

    private fun failWithNoStream() {
        availabilityJob?.cancel()
        audioAvailable = false
        _uiState.value = PlayerUiState.NoStream(currentAspectRatio)
    }

    private fun triggerTerminal(type: TerminalType) {
        if (isTerminal) return
        PlayerLogger.e(message = "[FLOW] Terminal camera error: $type. Stopping without fallback")
        isTerminal = true
        availabilityJob?.cancel()
        playbackJob?.cancel()
        webRtcTransport.release()
        hlsTransport.release()
        audioAvailable = false
        _uiState.value = PlayerUiState.TerminalError(type, currentAspectRatio)
    }

    private fun backoffMs(attempt: Int): Long = 500L shl (attempt - 1).coerceIn(0, 3)

    private fun NetworkStatus.isAvailable(): Boolean =
        this is NetworkStatus.AvailableWiFi || this is NetworkStatus.AvailableCellular
}