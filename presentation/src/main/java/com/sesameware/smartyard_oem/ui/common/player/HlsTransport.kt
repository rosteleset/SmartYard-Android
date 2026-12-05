package com.sesameware.smartyard_oem.ui.common.player

import android.content.Context
import android.view.View
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.ui.PlayerView
import com.google.android.exoplayer2.upstream.HttpDataSource
import com.sesameware.data.player.log.PlayerLogger
import com.sesameware.domain.interfaces.TerminalType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import kotlin.time.Duration.Companion.milliseconds

class HlsTransport(
    context: Context,
    private val mediaSourceFactory: FallbackMediaSourceFactory,
    private val playerViewProvider: () -> PlayerView?
) {
    companion object {
        private const val STABILITY_RESET_DELAY_MS = 15_000L
        private const val LL_HLS_STARTUP_TIMEOUT_MS = 8_000L
    }

    private var activeSink: ((TransportEvent) -> Unit)? = null
    private var attemptId = 0L
    private var firstFrameRendered = false
    private var stabilityJob: Job? = null
    private var startupJob: Job? = null
    private var loadErrorContext: HlsLoadErrorContext? = null
    private var scope: CoroutineScope? = null

    val hasFirstFrame: Boolean get() = firstFrameRendered

    private val callbacks = object : BaseCCTVPlayer.Callbacks {
        override fun onPlayerStateReady(player: DefaultCCTVPlayer) {
            val sink = activeSink ?: return
            val exo = player.getPlayer() ?: return

            exo.videoFormat?.let { format ->
                PlayerLogger.d(
                    "[HLS] video format: ${format.width}x${format.height} " +
                            "mime=${format.sampleMimeType} codecs=${format.codecs}"
                )
                if (format.width > 0 && format.height > 0) {
                    sink(TransportEvent.AspectRatioChanged(format.width.toFloat() / format.height.toFloat()))
                }
            }

            if (firstFrameRendered) scheduleStabilityNotification(exo, attemptId)
        }

        override fun onRenderFirstFrame() {
            val sink = activeSink ?: return
            val exo = player?.getPlayer() ?: return
            if (playerViewProvider()?.player !== exo ||
                exo.playbackState == Player.STATE_IDLE ||
                !exo.playWhenReady ||
                exo.playerError != null
            ) return

            startupJob?.cancel()
            startupJob = null
            firstFrameRendered = true
            sink(TransportEvent.FirstFrameRendered)
            if (exo.playbackState == Player.STATE_READY) {
                scheduleStabilityNotification(exo, attemptId)
            }
        }

        override fun onAudioAvailabilityChanged(isAvailable: Boolean) {
            activeSink?.invoke(TransportEvent.AudioAvailabilityChanged(isAvailable))
        }

        override fun onPlayerError(exception: Exception) {
            val sink = activeSink ?: return
            // Ignore an obsolete callback after the shared ExoPlayer changed sources.
            if (player?.getPlayer()?.playerError !== exception) return
            stabilityJob?.cancel()
            startupJob?.cancel()
            startupJob = null
            val event = classifyError(exception)
            activeSink = null
            val playbackException = exception as? PlaybackException
            val httpError = exception.findCause<HttpDataSource.InvalidResponseCodeException>()
            PlayerLogger.e(
                exception,
                "[HLS] Playback failed attempt=$attemptId event=${event.javaClass.simpleName}" +
                        " errorCode=${playbackException?.errorCode}" +
                        " httpCode=${httpError?.responseCode} firstFrame=$firstFrameRendered"
            )
            sink(event)
        }
    }

    private var player: DefaultCCTVPlayer? = DefaultCCTVPlayer(context, callbacks)

    fun start(
        url: String,
        enableSound: Boolean,
        oneUseInitialUrl: Boolean = false,
        isLowLatency: Boolean = false
    ): Flow<TransportEvent> = callbackFlow {
        val currentAttempt = ++attemptId
        startupJob?.cancel()
        stabilityJob?.cancel()
        val attemptLoadErrors = HlsLoadErrorContext()
        loadErrorContext = attemptLoadErrors
        scope = this
        firstFrameRendered = false
        activeSink = { event ->
            if (currentAttempt == attemptId) trySend(event)
        }

        val p = player
        val pv = playerViewProvider()
        PlayerLogger.i(
            "[HLS] Start attempt=$currentAttempt playerPresent=${p != null}" +
                    " viewPresent=${pv != null} visibility=${pv?.visibility}" +
                    " attached=${pv?.isAttachedToWindow} size=${pv?.width}x${pv?.height}"
        )
        if (p == null || pv == null) {
            PlayerLogger.e(message = "[HLS] Cannot start: player or view not initialized")
            trySend(TransportEvent.RecoverableError(IllegalStateException("HLS player not initialized")))
            activeSink = null
            scope = null
            loadErrorContext = null
            close()
            return@callbackFlow
        }

        val exo = p.getPlayer()
        if (pv.player !== exo) {
            pv.player = exo
        }

        val mediaSource = mediaSourceFactory.createSource(
            primaryUrl = "",
            fallbackUrl = url,
            oneUseInitialUrl = oneUseInitialUrl,
            isLowLatency = isLowLatency,
            loadErrorContext = attemptLoadErrors
        )
        if (isLowLatency) {
            startupJob = launch {
                delay(LL_HLS_STARTUP_TIMEOUT_MS.milliseconds)
                if (currentAttempt == attemptId && !firstFrameRendered) {
                    val sink = activeSink ?: return@launch
                    activeSink = null
                    stabilityJob?.cancel()
                    PlayerLogger.w("[HLS] LL-HLS startup timeout attempt=$currentAttempt")
                    sink(TransportEvent.StartupTimeout)
                }
            }
        }
        p.setMediaSource(mediaSource, enableSound = enableSound)
        p.seekToDefaultPosition()
        p.prepare()
        p.play()

        awaitClose {
            // A late cancellation from an older flow must not stop its replacement.
            if (currentAttempt == attemptId) {
                ++attemptId
                activeSink = null
                startupJob?.cancel()
                startupJob = null
                stabilityJob?.cancel()
                stabilityJob = null
                loadErrorContext = null
                scope = null
                firstFrameRendered = false
                p.stop()
            }
        }
    }

    private fun scheduleStabilityNotification(exo: Player, expectedAttempt: Long) {
        stabilityJob?.cancel()
        stabilityJob = scope?.launch {
            delay(STABILITY_RESET_DELAY_MS.milliseconds)
            if (expectedAttempt == attemptId &&
                firstFrameRendered &&
                exo.playbackState == Player.STATE_READY
            ) {
                activeSink?.invoke(TransportEvent.PlaybackStable)
            }
        }
    }

    private fun classifyError(exception: Exception): TransportEvent {
        val playbackException = exception as? PlaybackException
        if (playbackException?.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            return TransportEvent.RecoverableError(exception, isBehindLiveWindow = true)
        }

        val cause = playbackException?.cause ?: exception
        // Both ordinary and low-latency HLS retain manifest rejection classification.
        // Unclassified loads and segment/key failures must never imply protocol rejection.
        if (loadErrorContext?.isUnsupportedManifest(exception) == true) {
            return TransportEvent.ProtocolUnsupported(exception)
        }

        if (cause.isPermanentSslError()) {
            return TransportEvent.Terminal(TerminalType.SSL)
        }

        // UnknownHostException и временные сбои сети — НЕ терминальные, уходят на ретрай.
        return TransportEvent.RecoverableError(exception)
    }

    fun setMuted(muted: Boolean) {
        player?.isMuted = muted
    }

    fun videoSurfaceView(): View? =
        if (firstFrameRendered) playerViewProvider()?.videoSurfaceView else null

    fun awaitFrame(ready: () -> Unit): () -> Unit {
        val exo = playerViewProvider()?.player ?: return {}
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                ready()
            }
        }
        exo.addListener(listener)
        return { exo.removeListener(listener) }
    }

    fun release() {
        ++attemptId
        activeSink = null
        startupJob?.cancel()
        startupJob = null
        stabilityJob?.cancel()
        stabilityJob = null
        loadErrorContext = null
        scope = null
        firstFrameRendered = false
        playerViewProvider()?.player = null
        player?.releasePlayer()
        player = null
    }
}

private inline fun <reified T : Throwable> Throwable.findCause(): T? {
    var current: Throwable? = this
    while (current != null) {
        if (current is T) return current
        current = current.cause
    }
    return null
}

private fun Throwable.isPermanentSslError(): Boolean {
    var hasSsl = false
    var current: Throwable? = this
    while (current != null) {
        // Обрыв сокета/таймаут во время TLS handshake — транзиентный сетевой сбой.
        if (current is SocketException || current is SocketTimeoutException || current is EOFException) {
            return false
        }
        if (current is SSLException || current is CertificateException) {
            hasSsl = true
        }
        current = current.cause
    }
    return hasSsl
}