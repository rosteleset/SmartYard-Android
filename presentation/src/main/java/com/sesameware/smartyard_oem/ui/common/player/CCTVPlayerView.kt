package com.sesameware.smartyard_oem.ui.common.player

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.StringRes
import com.sesameware.smartyard_oem.databinding.ViewCctvPlayerBinding

/** Transport output only; screens own the independent preview underneath this view. */
class CCTVPlayerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    val binding = ViewCctvPlayerBinding.inflate(LayoutInflater.from(context), this, true)

    private enum class Output { WEB_RTC, HLS }
    private var selectedOutput: Output? = null

    init {
        binding.playerView.visibility = View.GONE
        binding.webRtcView.visibility = View.GONE
        resetSurfaces()
    }

    fun prepareWebRtcSurface() {
        resetSurfaces()
        selectedOutput = Output.WEB_RTC
        binding.playerView.visibility = View.GONE
        binding.webRtcView.visibility = View.VISIBLE
        timber.log.Timber.tag("PLAYER_DEBUG").d("[SURFACE] Selected WebRTC; waiting for first frame")
    }

    fun prepareHlsSurface() {
        resetSurfaces()
        selectedOutput = Output.HLS
        binding.webRtcView.visibility = View.GONE
        binding.playerView.visibility = View.VISIBLE
        timber.log.Timber.tag("PLAYER_DEBUG").d("[SURFACE] Selected HLS; waiting for first frame; output=%s", binding.playerView.videoSurfaceView?.javaClass?.simpleName)
    }

    // Hide pixels without destroying the selected output while it prepares/renders.
    fun resetSurfaces() {
        binding.playerView.alpha = 0f
        binding.playerView.videoSurfaceView?.alpha = 0f
        binding.webRtcView.alpha = 0f
    }

    fun showTerminalError(@StringRes messageRes: Int) {
        resetSurfaces()
        contentDescription = context.getString(messageRes)
    }

    fun showWebRtcSurface() {
        if (selectedOutput != Output.WEB_RTC) return
        timber.log.Timber.tag("PLAYER_DEBUG").d("[SURFACE] Reveal WebRTC after first frame")
        binding.playerView.alpha = 0f
        binding.playerView.videoSurfaceView?.alpha = 0f
        binding.webRtcView.alpha = 1f
        contentDescription = null
    }

    fun showHlsSurface() {
        if (selectedOutput != Output.HLS) return
        timber.log.Timber.tag("PLAYER_DEBUG").d("[SURFACE] Reveal HLS after first frame; output=%s webRtcVisibility=%s", binding.playerView.videoSurfaceView?.javaClass?.simpleName, binding.webRtcView.visibility)
        binding.webRtcView.alpha = 0f
        binding.playerView.videoSurfaceView?.alpha = 1f
        binding.playerView.alpha = 1f
        contentDescription = null
    }
}
