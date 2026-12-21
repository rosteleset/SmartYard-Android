package com.sesameware.data.repository

import android.os.SystemClock
import com.sesameware.data.BuildConfig
import com.sesameware.data.DataModule
import com.sesameware.data.player.log.PlayerLogger
import com.sesameware.domain.interfaces.MediaTrack
import com.sesameware.domain.interfaces.NetworkMonitor
import com.sesameware.domain.interfaces.TerminalType
import com.sesameware.domain.interfaces.WebRtcFailureReason
import com.sesameware.domain.interfaces.WebRtcState
import com.sesameware.domain.interfaces.WebRtcStreamingRepository
import com.sesameware.domain.model.NetworkStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.IOException
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.IceCandidateErrorEvent
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import kotlin.collections.firstNotNullOfOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.milliseconds

private class WhepHttpException(val code: Int, val protocolDisabled: Boolean) : Exception("WHEP HTTP $code")
private class WhepSignalingTimeoutException : Exception("WHEP signaling deadline exceeded")

class WebRtcStreamingRepositoryImpl(
    private val peerConnectionFactory: PeerConnectionFactory,
    private val okHttpClient: OkHttpClient,
    private val networkMonitor: NetworkMonitor
) : WebRtcStreamingRepository {

    override fun playStream(whepUrl: String): Flow<WebRtcState> = callbackFlow {
        // Reject malformed source data before allocating native WebRTC resources.
        val httpUrl = whepUrl.toHttpUrlOrNull()
        if (httpUrl == null) {
            PlayerLogger.w("[WRTC-SIG] Invalid WHEP URL; skipping WebRTC")
            trySend(WebRtcState.Fatal())
            close()
            return@callbackFlow
        }
        PlayerLogger.d("[WRTC-FLOW] Start WebRTC stream request")
        trySend(WebRtcState.Connecting)

        // Always emit configuration at stream start, even when the diagnostic is disabled.
        val h265OnlyRequested = BuildConfig.DEBUG && DataModule.DEBUG_WEBRTC_H265_ONLY
        PlayerLogger.i("[WRTC-CONFIG] streamStart debug=${BuildConfig.DEBUG}" +
                " h265OnlyFlag=${DataModule.DEBUG_WEBRTC_H265_ONLY} h265OnlyEffective=$h265OnlyRequested" +
                " nativeLoggingFlag=${DataModule.DEBUG_WEBRTC_DECODER_NATIVE_LOGGING}" +
                " nativeLoggingEffective=${BuildConfig.DEBUG && DataModule.DEBUG_WEBRTC_DECODER_NATIVE_LOGGING}")
        val diagnostics = WebRtcStartupDiagnostics()
        val readyToSendOffer = AtomicBoolean(false)
        var lastIceError: IceCandidateErrorEvent? = null

        val observer = configurePeerConnectionObserver(
            onIceCandidateError = { event ->
                lastIceError = event
                PlayerLogger.w(
                    "[WRTC-ICE] Candidate error: code=${event?.errorCode}"
                )
            },
            onIceConnectionChange = { newState ->
                PlayerLogger.i("[WRTC-CONN] ICE Connection State: ${newState?.name}")

                val hasWiFi = networkMonitor.networkStatus.value is NetworkStatus.AvailableWiFi
                val hasCellular = networkMonitor.networkStatus.value is NetworkStatus.AvailableCellular
                val networkAvailable = hasWiFi || hasCellular
                if (newState == PeerConnection.IceConnectionState.FAILED) {
                    val error = lastIceError
                    val isNetworkIssue = error?.errorCode == 701 || !networkAvailable

                    if (isNetworkIssue) {
                        val message =
                            "code=${error?.errorCode ?: 0} networkUnavailable=true"
                        PlayerLogger.w("ICE connection failed: $message")
                        trySend(WebRtcState.Fatal())
                        close()
                    } else {
                        val message =
                            "code=${error?.errorCode ?: -1}"
                        PlayerLogger.e(message = "ICE connection failed: $message")
                        trySend(WebRtcState.Fatal())
                        close()
                    }
                } else if (newState == PeerConnection.IceConnectionState.CONNECTED) {
                    PlayerLogger.d("[WRTC-CONN] ICE Connection Established")
                } else if (newState == PeerConnection.IceConnectionState.DISCONNECTED) {
                    PlayerLogger.w("[WRTC-FLOW] ICE Disconnected. Shutting down connection")
                    trySend(WebRtcState.Disconnected)
                    close()
                }
            },
            onIceCandidate = { candidate ->
                candidate?.let {
                    val parts = candidate.sdp.split(" ")
                    if (parts.size < 8) {
                        PlayerLogger.i("[WRTC-ICE] Ignoring malformed candidate")
                        return@let
                    }

                    val ip = parts[4]
                    val type = parts[7]
                    val hasIpv6Host = (type == "host") && ip.contains(":")
                    val hasSfrlx = type == "srflx"
                    PlayerLogger.i("[WRTC-ICE] Candidate gathered: $type")

                    if (hasIpv6Host || hasSfrlx) {
                        readyToSendOffer.set(true)
                    }
                }
            }
        )

        val rtcConfig = PeerConnection.RTCConfiguration(
            listOfNotNull(
                DataModule.providerConfig.stunUrl,
                "stun:stun.l.google.com:19302"
            ).map { it.toIceServer() }
        ).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceCandidatePoolSize = 2
        }

        val peerConnection = peerConnectionFactory.createPeerConnection(rtcConfig, observer) ?: run {
            PlayerLogger.e(message = "[WRTC-ERR] Failed to create PeerConnection")
            trySend(WebRtcState.Error)
            close()
            return@callbackFlow
        }
        PlayerLogger.i("[WRTC-CONN] PeerConnection created")

        val videoTransceiver = peerConnection.addTransceiver(
            MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
        )
        peerConnection.addTransceiver(
            MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
        )

        val signalingJob = launch(Dispatchers.IO) {
            try {
                // One deadline covers offer creation, gathering, all HTTP attempts/body reads,
                // retry backoff, and remote-description readiness. Never restart per attempt.
                val signalingReady = withTimeoutOrNull(8_000.milliseconds) {
                    val preferenceStatus = if (h265OnlyRequested) {
                        applyH265OnlyDiagnostic(videoTransceiver)
                    } else "disabled"
                    PlayerLogger.i("[WRTC-H265] beforeOffer requested=$h265OnlyRequested preferenceStatus=$preferenceStatus")
                    PlayerLogger.i("[WRTC-SIG] Creating SDP Offer...")
                    val constraints = MediaConstraints().apply {
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                    }
                    val offer = peerConnection.createOfferSuspend(constraints)
                    if (!isActive) throw CancellationException("WebRTC session cancelled")
                    if (BuildConfig.DEBUG) {
                        logOfferCodecSummary(offer.description, h265OnlyRequested, preferenceStatus)
                    }

                    PlayerLogger.i("[WRTC-SIG] SDP Offer created. Setting Local Description...")
                    peerConnection.setLocalDescriptionSuspend(offer)
                    if (!isActive) throw CancellationException("WebRTC session cancelled")

                    PlayerLogger.i("[WRTC-SIG] Local Description set")

                    val timeoutMs = 1500
                    PlayerLogger.i("[WRTC-ICE] Gathering ICE candidates (Timeout: ${timeoutMs}ms)...")
                    val gatheredBeforeTimeout = withTimeoutOrNull(timeoutMs.milliseconds) {
                        val isComplete = PeerConnection.IceGatheringState.COMPLETE
                        while (
                            peerConnection.iceGatheringState() != isComplete || !readyToSendOffer.get()
                        ) {
                            delay(20.milliseconds)
                        }
                        true
                    }

                    if (gatheredBeforeTimeout == null) {
                        PlayerLogger.w("[WRTC-ICE] ICE gathering timed out.")
                    } else {
                        PlayerLogger.d("[WRTC-ICE] ICE gathering optimal condition met.")
                    }

                    if (!isActive) throw CancellationException("WebRTC session cancelled")

                    val localSdp = peerConnection.localDescription.description

                    var remoteSdp: String? = null
                    var lastException: Exception? = null
                    val maxHttpAttempts = 3
                    var httpDelayMs = 500L

                    for (attempt in 1..maxHttpAttempts) {
                        if (!isActive) throw CancellationException("WebRTC session cancelled")
                        try {
                            if (attempt > 1) {
                                PlayerLogger.i("[WRTC-SIG] Retrying WHEP POST request (Attempt $attempt/$maxHttpAttempts)...")
                            } else {
                                PlayerLogger.i("[WRTC-SIG] Sending WHEP POST request to Signaling Server...")
                            }

                            val request = Request.Builder()
                                .url(httpUrl)
                                .post(
                                    localSdp
                                        .toRequestBody("application/sdp".toMediaType())
                                )
                                .build()

                            remoteSdp = okHttpClient.newCall(request).awaitWhepSdp()
                            break
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: WhepHttpException) {
                            throw e
                        } catch (e: Exception) {
                            if (e.isSslException() || e.isUnknownHostException()) {
                                // Certificate/TLS errors and host resolution failures cannot be recovered by retrying.
                                throw e
                            }
                            if (e is IOException) {
                                lastException = e
                                PlayerLogger.w("[WRTC-SIG] WHEP POST transport error attempt=$attempt/$maxHttpAttempts type=${e.javaClass.simpleName}")
                                if (attempt < maxHttpAttempts) {
                                    delay(httpDelayMs.milliseconds)
                                    httpDelayMs *= 2
                                }
                            } else {
                                throw e
                            }
                        }
                    }

                    if (remoteSdp == null) {
                        throw lastException ?: IOException("WHEP request failed after $maxHttpAttempts attempts")
                    }

                    if (!isActive) throw CancellationException("WebRTC session cancelled")
                    PlayerLogger.d("[WRTC-SIG] Remote SDP received")

                    PlayerLogger.i("[WRTC-SIG] Setting Remote Description (Answer)...")
                    peerConnection.setRemoteDescriptionSuspend(
                        SessionDescription(
                            SessionDescription.Type.ANSWER,
                            remoteSdp
                        )
                    )
                    if (!isActive) throw CancellationException("WebRTC session cancelled")
                    PlayerLogger.i("[WRTC-SIG] Remote Description set")
                    true
                }
                // withTimeoutOrNull recognizes only its own timeout; parent cancellation propagates.
                if (signalingReady == null) throw WhepSignalingTimeoutException()

                val activeReceivers = peerConnection.receivers
                val videoTrack = activeReceivers.getTrack<VideoTrack>()
                val audioTrack = activeReceivers.getTrack<AudioTrack>()

                if (videoTrack != null) PlayerLogger.d("[WRTC-MEDIA] Remote Video track extracted")
                else PlayerLogger.w("[WRTC-MEDIA] Missing Remote Video track")

                if (audioTrack != null) PlayerLogger.d("[WRTC-MEDIA] Remote Audio track extracted")
                else PlayerLogger.w("[WRTC-MEDIA] Missing Remote Audio track")

                runCatching { videoTrack?.setEnabled(false) }
                runCatching { audioTrack?.setEnabled(false) }

                PlayerLogger.d("[WRTC-FLOW] Yielding Connected: signaling ready, NOT media/renderer ready")
                val connectedAtMs = SystemClock.elapsedRealtime()
                val connectedResult = trySend(WebRtcState.Connected(
                    videoTrack = videoTrack?.let { WebRtcMediaTrack(it) },
                    audioTrack = audioTrack?.let { WebRtcMediaTrack(it) }
                ))
                if (BuildConfig.DEBUG && connectedResult.isSuccess) {
                    diagnostics.start(this@callbackFlow, peerConnection, connectedAtMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: WhepSignalingTimeoutException) {
                if (!isActive) throw CancellationException("WebRTC session cancelled")
                PlayerLogger.w("[WRTC-SIG] Overall signaling deadline exceeded (8000ms)")
                trySend(WebRtcState.Fatal(WebRtcFailureReason.SIGNALING_TIMEOUT))
                close()
            } catch (e: WhepHttpException) {
                if (!isActive) throw CancellationException("WebRTC session cancelled")
                val reason = if (e.protocolDisabled) WebRtcFailureReason.PROTOCOL_DISABLED
                    else WebRtcFailureReason.GENERIC_FAILURE
                PlayerLogger.w("[WRTC-SIG] WHEP refused code=${e.code} reason=$reason")
                trySend(WebRtcState.Fatal(reason))
                close()
            } catch (e: Throwable) {
                if (!isActive) throw CancellationException("WebRTC session cancelled")
                when {
                    e.isSslException() -> {
                        PlayerLogger.e(message = "[WHEP] Terminal SSL/TLS error")
                        trySend(WebRtcState.Terminal(TerminalType.SSL))
                        close()
                    }
                    e.isUnknownHostException() -> {
                        PlayerLogger.e(message = "[WHEP] Terminal host resolution error")
                        trySend(WebRtcState.Terminal(TerminalType.UNAVAILABLE))
                        close()
                    }
                    e is IOException -> {
                        val message = "[WHEP] Network/Transport error type=${e.javaClass.simpleName}"
                        PlayerLogger.e(message = message)
                        trySend(WebRtcState.Fatal())
                        close()
                    }
                    else -> {
                        if (isActive) {
                            PlayerLogger.e(message = "[WRTC-ERR] WHEP connection failure type=${e.javaClass.simpleName}")
                            trySend(WebRtcState.Fatal())
                            close()
                        }
                    }
                }
            }
        }

        awaitClose {
            PlayerLogger.i("[WRTC-CONN] Disconnecting and cleaning up WebRTC...")
            signalingJob.cancel()
            // Gate new native stats requests and cancel polling before freeing the native PC.
            diagnostics.stop()
            runCatching { peerConnection.close() }
            runCatching { peerConnection.dispose() }
            PlayerLogger.d("[WRTC-FLOW] WebRTC PeerConnection disposed")
        }
    }

    /** Diagnostic for the known H265-only camera, not a production codec policy. */
    private fun applyH265OnlyDiagnostic(transceiver: RtpTransceiver?): String {
        PlayerLogger.i("[WRTC-H265] apply entered transceiverPresent=${transceiver != null}")
        if (transceiver == null) {
            PlayerLogger.w("[WRTC-H265] No video transceiver; keeping default codecs")
            return "no-transceiver"
        }
        return try {
            // Antmedia 2.17.1 exposes kind as MediaStreamTrack.MediaType (not a String).
            val codecs = peerConnectionFactory
                .getRtpReceiverCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
            val namedH265 = codecs.filter { it.name.equals("H265", ignoreCase = true) }
            val h265 = namedH265.filter { it.kind == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }
            PlayerLogger.i("[WRTC-H265] receiverCapabilities total=${codecs.size}" +
                    " video=${codecs.count { it.kind == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }}" +
                    " h265ByName=${namedH265.size} h265Video=${h265.size}")
            codecs.take(64).forEachIndexed { index, codec ->
                // Only codec metadata; never dump a capability object or arbitrary fmtp values.
                val safeParams = codec.parameters.orEmpty().entries.take(24).joinToString(",") { (key, value) ->
                    val safeKey = key.takeIf { it in safeNumericFmtpKeys } ?: "other"
                    val safeValue = if (safeKey in safeNumericFmtpKeys &&
                        value.matches(Regex("[0-9a-fA-F.,-]{1,80}"))) value else "<redacted>"
                    "$safeKey=$safeValue"
                }
                PlayerLogger.i("[WRTC-CAPS] index=$index name=${safeCodecName(codec.name)}" +
                        " kind=${codec.kind?.name ?: "null"} pt=${codec.preferredPayloadType}" +
                        " params={$safeParams} paramCount=${codec.parameters?.size ?: 0}")
            }
            if (codecs.size > 64) PlayerLogger.i("[WRTC-CAPS] truncated=true")
            if (h265.isEmpty()) {
                PlayerLogger.w("[WRTC-H265] No matching H265 video capability; keeping default codecs")
                "no-matching-capability"
            } else {
                // Omit RTX: do not guess apt associations or reuse an unrelated RTX capability.
                transceiver.setCodecPreferences(h265)
                PlayerLogger.i("[WRTC-H265] setCodecPreferences returned (void; NOT confirmation)" +
                        " variants=${h265.size} preferredPT=${h265.map { it.preferredPayloadType }} RTX omitted")
                "requested-unverified"
            }
        } catch (e: Exception) {
            PlayerLogger.w("[WRTC-H265] Preference exception=${e.javaClass.simpleName}; restoring defaults")
            val restored = runCatching { transceiver.setCodecPreferences(emptyList()) }.isSuccess
            PlayerLogger.w("[WRTC-H265] defaultPreferencesResetReturned=$restored (void API)")
            "exception-reset-returned-$restored"
        }
    }

    /** Read only video payload IDs and rtpmap codec names. No SDP lines leave this method. */
    private fun logOfferCodecSummary(sdp: String, requested: Boolean, preferenceStatus: String) {
        runCatching {
            val sections = mutableListOf<MutableList<Int>>()
            val mappings = mutableListOf<MutableMap<Int, String>>()
            var videoIndex: Int? = null
            sdp.lineSequence().forEach { raw ->
                val line = raw.trimEnd('\r')
                if (line.startsWith("m=")) {
                    videoIndex = null
                    if (line.startsWith("m=video ")) {
                        sections.add(line.split(' ').drop(3).mapNotNull { it.toIntOrNull() }
                            .filter { it in 0..127 }.take(128).toMutableList())
                        mappings.add(mutableMapOf())
                        videoIndex = sections.lastIndex
                    }
                } else if (videoIndex != null) {
                    val match = rtpMapSummaryPattern.matchEntire(line)
                    if (match != null) {
                        val pt = match.groupValues[1].toIntOrNull()
                        if (pt != null && pt in 0..127) {
                            mappings[videoIndex][pt] = safeCodecName(match.groupValues[2])
                        }
                    }
                }
            }
            val reflected = sections.isNotEmpty() && sections.indices.all { index ->
                sections[index].isNotEmpty() && sections[index].all { mappings[index][it] == "H265" }
            }
            val summary = sections.indices.take(8).joinToString("; ") { index ->
                "video[$index]=${sections[index].joinToString(",") { "$it:${mappings[index][it] ?: "unknown"}" }}"
            }
            val result = if (!requested) "not-requested" else if (reflected) "yes" else "NO"
            PlayerLogger.i("[WRTC-OFFER] requested=$requested preferenceStatus=$preferenceStatus" +
                    " h265OnlyReflected=$result videoSections=${sections.size} $summary")
            if (requested && !reflected) {
                PlayerLogger.w("[WRTC-H265] Created offer is NOT H265-only; no SDP munging or retry performed")
            }
        }.onFailure {
            PlayerLogger.w("[WRTC-OFFER] Summary unavailable exception=${it.javaClass.simpleName}")
        }
    }

    private fun safeCodecName(name: String?): String =
        diagnosticCodecNames.firstOrNull { it.equals(name, ignoreCase = true) } ?: "other"

    private companion object {
        val diagnosticCodecNames = setOf("H265", "H264", "VP8", "VP9", "AV1", "AV1X", "rtx", "red", "ulpfec", "flexfec-03")
        val safeNumericFmtpKeys = setOf("profile-id", "profile-level-id", "level-id", "tier-flag",
            "level-asymmetry-allowed", "packetization-mode", "apt", "max-fs", "max-fr", "max-br",
            "max-mbps", "max-dpb", "interop-constraints", "sprop-max-don-diff")
        val rtpMapSummaryPattern = Regex("a=rtpmap:([0-9]{1,3}) ([A-Za-z0-9_-]{1,32})/[0-9]+(?:/[0-9]+)?")
    }
}

/** One compact startup sample per second. Decoded frames do not imply presentation. */
private class WebRtcStartupDiagnostics {
    private val sessionId = nextSessionId.incrementAndGet()
    private val active = AtomicBoolean(true)
    private val requestLock = Any()
    private var pollingJob: Job? = null

    fun start(scope: CoroutineScope, peerConnection: PeerConnection, connectedAt: Long) {
        synchronized(requestLock) {
            if (!active.get()) return
            pollingJob = scope.launch(Dispatchers.IO) {
                val deadlineMs = connectedAt + 10_000L
                var nextSampleAtMs = connectedAt + 1_000L
                try {
                    while (isActive && active.get()) {
                        val waitMs = nextSampleAtMs - SystemClock.elapsedRealtime()
                        if (waitMs > 0) delay(waitMs)
                        if (SystemClock.elapsedRealtime() >= deadlineMs) break
                        val report = CompletableDeferred<RTCStatsReport>()
                        // Gate native access against disposal. Late callbacks only touch Java objects.
                        val connectionState = synchronized(requestLock) {
                            if (!active.get() || !isActive) return@launch
                            val state = "PC=${peerConnection.connectionState()}, ICE=${peerConnection.iceConnectionState()}"
                            peerConnection.getStats { stats ->
                                if (active.get()) report.complete(stats)
                            }
                            state
                        }
                        val remainingMs = deadlineMs - SystemClock.elapsedRealtime()
                        if (remainingMs <= 0) break
                        val snapshot = withTimeoutOrNull(minOf(1_000L, remainingMs).milliseconds) { report.await() }
                        if (!isActive || !active.get()) return@launch
                        val now = SystemClock.elapsedRealtime()
                        val prefix = "[WRTC-DIAG] session=$sessionId connected+${now - connectedAt}ms $connectionState\n"
                        if (snapshot == null) {
                            PlayerLogger.i("$prefix, stats=timeout")
                        } else if (logReport(snapshot, prefix)) {
                            return@launch
                        }
                        // Keep one-second cadence; skip missed ticks instead of emitting a burst.
                        nextSampleAtMs += 1_000L
                        if (nextSampleAtMs <= now) nextSampleAtMs = now + 1_000L
                    }
                } catch (e: Exception) {
                    // Diagnostic failures must never change stream/fallback behavior.
                    if (e is CancellationException) throw e
                    if (isActive) PlayerLogger.w("[WRTC-CONN] Startup stats stopped type=${e.javaClass.simpleName}")
                } finally {
                    active.set(false)
                }
            }
        }
    }

    fun stop() {
        synchronized(requestLock) {
            active.set(false)
            pollingJob?.cancel()
        }
    }

    private fun logReport(report: RTCStatsReport, prefix: String): Boolean {
        val stats = report.statsMap
        val videos = stats.values.filter {
            it.type == "inbound-rtp" && (it.members["kind"] == "video" || it.members["mediaType"] == "video")
        }
        if (videos.isEmpty()) {
            PlayerLogger.i("${prefix}videoStats=unavailable")
            return false
        }
        // Log every SSRC (including multiple streams/repair entries) before deciding to stop.
        videos.forEach { video ->
            val transport = (video.members["transportId"] as? String)?.let { stats[it] }
                ?: stats.values.firstOrNull { it.type == "transport" }
            val pair = (transport?.members?.get("selectedCandidatePairId") as? String)?.let { stats[it] }
                ?: stats.values.firstOrNull {
                    it.type == "candidate-pair" && (it.members["selected"] == true || it.members["nominated"] == true)
                }
            val rttMs = (pair?.members?.get("currentRoundTripTime") as? Number)?.let { (it.toDouble() * 1_000).toLong() }
            val codecId = video.members["codecId"] as? String
            val codec = codecId?.let { stats[it] }?.takeIf { it.type == "codec" }
            val codecFields = listOf("mimeType", "payloadType", "sdpFmtpLine").joinToString(", ") { key ->
                "$key=${codec?.members?.get(key) ?: "unavailable"}"
            }
            val fields = videoFields.mapNotNull { key ->
                video.members[key]?.let { value ->
                    if (key == "jitter") {
                        (value as? Number)?.let { "jitterMs=${(it.toDouble() * 1_000).toLong()}" }
                    } else "$key=$value"
                }
            }.joinToString(", ")
            PlayerLogger.i("${prefix}inboundId=${video.id}, ssrc=${video.members["ssrc"] ?: "unavailable"}," +
                    " codecId=${codecId ?: "unavailable"}, codecResolved=${codec != null}, $codecFields," +
                    " decoderImplementation=${video.members["decoderImplementation"] ?: "unavailable"}," +
                    " DTLS=${transport?.members?.get("dtlsState") ?: "unknown"}, rttMs=${rttMs ?: "unknown"}, $fields")
        }
        val decoded = videos.any { (it.members["framesDecoded"] as? Number)?.toLong()?.let { count -> count > 0 } == true }
        if (decoded) PlayerLogger.i("${prefix}startup=decoded (stop polling; not proof of rendering)")
        return decoded
    }

    companion object {
        private val nextSessionId = AtomicLong()
        private val videoFields = listOf(
            "bytesReceived", "packetsReceived", "packetsLost", "jitter",
            "framesReceived", "framesDecoded", "keyFramesDecoded", "framesDropped", "pliCount", "nackCount"
        )
    }
}

/**
 * Keep the continuation (and its cancellation hook) alive through the entire body read.
 * executeSuspend() alone relinquishes cancellation ownership as soon as headers arrive.
 * Reading on OkHttp's callback thread lets the deadline resume the coroutine immediately;
 * cancellation also closes the socket while body.string() is blocked.
 */
private suspend fun Call.awaitWhepSdp(): String = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                val sdp = response.use {
                    if (!cont.isActive) return
                    if (!it.isSuccessful) {
                        // Bound diagnostic input; never retain or log arbitrary server responses.
                        val refusal = it.peekBody(4_096L).string().trim()
                        throw WhepHttpException(it.code, isExplicitWhepRefusal(it.code, refusal))
                    }
                    it.body?.string()?.takeIf(String::isNotBlank)
                        ?: throw IOException("Empty WHEP SDP")
                }
                if (cont.isActive) cont.resume(sdp)
            } catch (e: Exception) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    })
}

private fun isExplicitWhepRefusal(code: Int, body: String): Boolean {
    if (code !in 400..499) return false
    // Status alone (especially 403) is NOT evidence of protocol support. Match only
    // explicit known refusal messages, including a JSON error envelope if present.
    val message = if (body.startsWith("{")) {
        runCatching { org.json.JSONObject(body).optString("error") }.getOrNull() ?: return false
    } else body
    return message.trim().trimEnd('.').lowercase(java.util.Locale.ROOT) in setOf(
        "webrtc is disabled", "webrtc disabled", "whep is disabled", "whep disabled",
        "webrtc is not enabled", "whep is not enabled", "protocol disabled"
    )
}

private suspend fun PeerConnection.createOfferSuspend(constraints: MediaConstraints): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) {
                if (cont.isActive) cont.resume(sdp)
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String) {
                if (cont.isActive) cont.resumeWithException(Exception("Offer creation failed: $error"))
            }
            override fun onSetFailure(error: String) {}
        }, constraints)
    }

private suspend fun PeerConnection.setLocalDescriptionSuspend(sdp: SessionDescription): Unit =
    suspendCancellableCoroutine { cont ->
        setLocalDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onSetSuccess() {
                if (cont.isActive) cont.resume(Unit)
            }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String) {
                if (cont.isActive) cont.resumeWithException(Exception("Set Local SDP failed: $error"))
            }
        }, sdp)
    }

private suspend fun PeerConnection.setRemoteDescriptionSuspend(sdp: SessionDescription): Unit =
    suspendCancellableCoroutine { cont ->
        setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onSetSuccess() {
                if (cont.isActive) cont.resume(Unit)
            }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String) {
                if (cont.isActive) cont.resumeWithException(Exception("Set Remote SDP failed: $error"))
            }
        }, sdp)
    }

private fun String.toIceServer() = PeerConnection.IceServer.builder(this).createIceServer()

private inline fun <reified T : MediaStreamTrack> List<RtpReceiver>.getTrack(): T? =
    firstNotNullOfOrNull { it.track() as? T }

class WebRtcMediaTrack(val rtcTrack: MediaStreamTrack) : MediaTrack

private inline fun configurePeerConnectionObserver(
    crossinline onSignalingChange: (PeerConnection.SignalingState?) -> Unit = { _ -> },
    crossinline onIceConnectionChange: (PeerConnection.IceConnectionState?) -> Unit = { _ -> },
    crossinline onConnectionChange: (PeerConnection.PeerConnectionState?) -> Unit = { _ -> },
    crossinline onIceConnectionReceivingChange: (Boolean) -> Unit = { _ -> },
    crossinline onIceGatheringChange: (PeerConnection.IceGatheringState?) -> Unit = { _ -> },
    crossinline onIceCandidate: (IceCandidate?) -> Unit = { _ -> },
    crossinline onIceCandidateError: (IceCandidateErrorEvent?) -> Unit = { _ -> },
    crossinline onIceCandidatesRemoved: (Array<out IceCandidate?>?) -> Unit = { _ -> },
    crossinline onAddStream: (MediaStream?) -> Unit = { _ -> },
    crossinline onRemoveStream: (MediaStream?) -> Unit = { _ -> },
    crossinline onDataChannel: (DataChannel?) -> Unit = { _ -> },
    crossinline onRenegotiationNeeded: () -> Unit = {},
): PeerConnection.Observer =
    object : PeerConnection.Observer {
        override fun onSignalingChange(p0: PeerConnection.SignalingState?) {
            onSignalingChange.invoke(p0)
        }

        override fun onIceConnectionChange(p0: PeerConnection.IceConnectionState?) {
            onIceConnectionChange.invoke(p0)
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            onConnectionChange.invoke(newState)
        }

        override fun onIceConnectionReceivingChange(p0: Boolean) {
            onIceConnectionReceivingChange.invoke(p0)
        }

        override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {
            onIceGatheringChange.invoke(p0)
        }

        override fun onIceCandidate(p0: IceCandidate?) {
            onIceCandidate.invoke(p0)
        }

        override fun onIceCandidateError(event: IceCandidateErrorEvent?) {
            onIceCandidateError.invoke(event)
        }

        override fun onIceCandidatesRemoved(p0: Array<out IceCandidate?>?) {
            onIceCandidatesRemoved.invoke(p0)
        }

        override fun onAddStream(p0: MediaStream?) {
            onAddStream.invoke(p0)
        }

        override fun onRemoveStream(p0: MediaStream?) {
            onRemoveStream.invoke(p0)
        }

        override fun onDataChannel(p0: DataChannel?) {
            onDataChannel.invoke(p0)
        }

        override fun onRenegotiationNeeded() {
            onRenegotiationNeeded.invoke()
        }
    }

private fun Throwable.isUnknownHostException(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is UnknownHostException) return true
        val simpleName = current.javaClass.simpleName
        if (simpleName == "UnknownHostException" || current.javaClass.name.endsWith(".UnknownHostException")) return true
        val msg = current.message
        if (msg != null && (msg.contains("UnknownHostException", ignoreCase = true) || msg.contains("Unable to resolve host", ignoreCase = true))) {
            return true
        }
        current = current.cause
    }
    return false
}

private fun Throwable.isSslException(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is SSLException) return true
        val simpleName = current.javaClass.simpleName
        if (simpleName.contains("SSL", ignoreCase = true) || simpleName.contains("Cert", ignoreCase = true)) return true
        val msg = current.message
        if (msg != null && (msg.contains("SSL", ignoreCase = true) || msg.contains("Certificate", ignoreCase = true))) {
            return true
        }
        current = current.cause
    }
    return false
}
