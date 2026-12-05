package com.sesameware.smartyard_oem.ui.common.player

import com.sesameware.domain.interfaces.TerminalType

enum class ActiveTransport { WEBRTC, LL_HLS, HLS, FRESH_HLS }

sealed interface TransportEvent {
    data object FirstFrameRendered : TransportEvent
    data object PlaybackStable : TransportEvent
    /** LL-HLS did not render its initial frame within the startup deadline. */
    data object StartupTimeout : TransportEvent
    data class AspectRatioChanged(val ratio: Float) : TransportEvent
    data class AudioAvailabilityChanged(val available: Boolean) : TransportEvent
    data class RecoverableError(
        val cause: Exception,
        val isBehindLiveWindow: Boolean = false
    ) : TransportEvent
    data class ProtocolUnsupported(val cause: Exception) : TransportEvent
    data class FatalFallback(val reason: String) : TransportEvent
    data class Terminal(val type: TerminalType) : TransportEvent
}

sealed interface PlayerUiState {
    val aspectRatio: Float

    data class Loading(override val aspectRatio: Float = 16f / 9f) : PlayerUiState
    data class Playing(
        val transport: ActiveTransport,
        override val aspectRatio: Float,
        val audioAvailable: Boolean,
        val isMuted: Boolean
    ) : PlayerUiState
    data class NoStream(override val aspectRatio: Float) : PlayerUiState
    data class TerminalError(
        val type: TerminalType,
        override val aspectRatio: Float
    ) : PlayerUiState
}