package com.sesameware.domain.interfaces

import kotlinx.coroutines.flow.Flow

interface MediaTrack

interface WebRtcStreamingRepository {
    fun playStream(whepUrl: String): Flow<WebRtcState>
}

sealed interface WebRtcState {
    data object Idle : WebRtcState
    data object Connecting : WebRtcState
    data class Connected(val videoTrack: MediaTrack?, val audioTrack: MediaTrack?) : WebRtcState
    data object Error : WebRtcState
    data class Fatal(val reason: WebRtcFailureReason = WebRtcFailureReason.GENERIC_FAILURE) : WebRtcState
    data class Terminal(val type: TerminalType) : WebRtcState
    data object Disconnected : WebRtcState
}

enum class WebRtcFailureReason {
    PROTOCOL_DISABLED,
    SIGNALING_TIMEOUT,
    GENERIC_FAILURE
}

enum class TerminalType {
    SSL,
    UNAVAILABLE
}