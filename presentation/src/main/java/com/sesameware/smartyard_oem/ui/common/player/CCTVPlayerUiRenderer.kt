package com.sesameware.smartyard_oem.ui.common.player

import android.view.View
import androidx.core.view.isVisible
import com.sesameware.domain.interfaces.TerminalType
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.TouchInterceptorZoomLayout

class CCTVPlayerUiRenderer(
    private val playerView: CCTVPlayerView,
    private val progressBar: View,
    private val noStream: View,
    private val muteButton: View,
    private val zoomLayout: TouchInterceptorZoomLayout,
    private val onToggleMute: () -> Unit
) {
    fun render(state: PlayerUiState) {
        zoomLayout.setAspectRatio(state.aspectRatio)

        when (state) {
            is PlayerUiState.Loading -> {
                playerView.resetSurfaces()
                progressBar.isVisible = true
                noStream.isVisible = false
                updateMuteButton(available = false, isMuted = true)
            }
            is PlayerUiState.Playing -> {
                if (state.transport == ActiveTransport.WEBRTC) {
                    playerView.showWebRtcSurface()
                } else {
                    playerView.showHlsSurface()
                }
                progressBar.isVisible = false
                noStream.isVisible = false
                updateMuteButton(available = state.audioAvailable, isMuted = state.isMuted)
            }
            is PlayerUiState.NoStream -> {
                playerView.resetSurfaces()
                progressBar.isVisible = false
                noStream.isVisible = true
                updateMuteButton(available = false, isMuted = true)
            }
            is PlayerUiState.TerminalError -> {
                playerView.resetSurfaces()
                progressBar.isVisible = false
                noStream.isVisible = true
                updateMuteButton(available = false, isMuted = true)
                val messageRes = when (state.type) {
                    TerminalType.SSL -> R.string.cctv_terminal_error_ssl
                    TerminalType.UNAVAILABLE -> R.string.cctv_terminal_error_unavailable
                }
                playerView.showTerminalError(messageRes)
            }
        }
    }

    private fun updateMuteButton(available: Boolean, isMuted: Boolean) {
        muteButton.isVisible = available
        muteButton.isSelected = isMuted
        muteButton.setOnClickListener(if (available) { _ -> onToggleMute() } else null)
    }

    fun clear() {
        playerView.resetSurfaces()
        muteButton.setOnClickListener(null)
        muteButton.isVisible = false
    }
}