package com.sesameware.smartyard_oem.ui.main.address.cctv_video.player

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ProgressBar
import androidx.core.net.toUri
import androidx.core.view.isVisible
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.PlaybackParameters
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.Tracks
import com.google.android.exoplayer2.mediacodec.MediaCodecUtil
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector
import com.google.android.exoplayer2.ui.PlayerView
import com.google.android.exoplayer2.util.EventLogger
import com.google.android.exoplayer2.util.MimeTypes
import com.google.android.exoplayer2.video.VideoSize
import com.sesameware.data.BuildConfig
import timber.log.Timber

abstract class BaseCCTVPlayer {
    open var isMuted: Boolean = true
    abstract fun play()
    abstract fun pause()
    abstract fun stop()
    abstract fun seekTo(position: Long)
    abstract fun currentPosition(): Long
    abstract fun mediaDuration(): Long
    abstract fun setPlaybackSpeed(speed: Float)
    abstract fun isReady(): Boolean
    abstract fun isPlaying(): Boolean
    abstract fun isEnded(): Boolean
    abstract fun isIdle(): Boolean
    abstract fun prepareMedia(mediaUrl: String?, from: Long = INVALID_POSITION, mediaDuration: Long = INVALID_DURATION, seekMediaTo: Long = 0L, doPlay: Boolean = false)
    abstract fun releasePlayer()
    open var playWhenReady: Boolean = false

    interface Callbacks {
        fun onPlayerStateReady(player: ExoPlayer) {}
        fun onPlayerStateEnded(player: ExoPlayer) {}
        fun onPlayerStateBuffering(player: ExoPlayer) {}
        fun onPlayerStateIdle() {}
        fun onPlayerError(exception: Exception) {}
        fun onRenderFirstFrame() {}
        fun onVideoSizeChanged(videoSize: VideoSize) {}
        fun onAudioAvailabilityChanged(isAvailable: Boolean, player: ExoPlayer) {}
        fun onMutedChanged(muted: Boolean) {}
    }

    companion object {
        const val INVALID_POSITION = -1L
        const val INVALID_DURATION = -1L
    }
}

class DefaultCCTVPlayer(
    private val applicationContext: Context,
    private var callbacks: Callbacks? = null
) : BaseCCTVPlayer() {

    val defaultCallbacks get() = (callbacks as? DefaultCctvPlayerCallbacks)

    private var mPlayer: ExoPlayer? = null

    override var isMuted: Boolean = false
        set(value) {
            field = value
            mPlayer?.volume = if (value) 0.0f else 1.0f
        }

    override var playWhenReady: Boolean
        get() = mPlayer?.playWhenReady == true
        set(value) {
            mPlayer?.playWhenReady = value
        }

    init {
        createPlayer()
    }

    private fun createPlayer() {
        Timber.d("__P__ createPlayer called")

        val (maxWidth, maxHeight) = getMaxSupportedVideoSize()
        val trackSelector = DefaultTrackSelector(applicationContext)
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setExceedVideoConstraintsIfNecessary(false)
            .setMaxVideoSize(maxWidth, maxHeight)
            .build()

        val sharedDataSourceFactory = VideoCacheManager.getCacheDataSourceFactory(applicationContext)
        val mediaSourceFactory = DefaultMediaSourceFactory(applicationContext)
            .setDataSourceFactory(sharedDataSourceFactory)


        mPlayer = ExoPlayer.Builder(applicationContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .setTrackSelector(trackSelector)
            .build()

        mPlayer?.volume = 0.0f
        if (BuildConfig.DEBUG) {
            mPlayer?.addAnalyticsListener(EventLogger())
        }

        mPlayer?.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> mPlayer?.let { callbacks?.onPlayerStateReady(it) }
                    Player.STATE_ENDED -> mPlayer?.let { callbacks?.onPlayerStateEnded(it) }
                    Player.STATE_BUFFERING -> mPlayer?.let { callbacks?.onPlayerStateBuffering(it) }
                    Player.STATE_IDLE -> callbacks?.onPlayerStateIdle()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                super.onPlayerError(error)

                Timber.d("__P__  Player error: ${error.errorCode} - ${error.message}")
                callbacks?.onPlayerError(error)
            }

            override fun onTracksChanged(tracks: Tracks) {
                super.onTracksChanged(tracks)

                val isAvailable = containsAudioTrack(tracks.groups)
                mPlayer?.let {
                    callbacks?.onAudioAvailabilityChanged(isAvailable, it)
                }
            }

            override fun onRenderedFirstFrame() {
                super.onRenderedFirstFrame()

                Timber.d("__P__  Player rendered first frame")
                callbacks?.onRenderFirstFrame()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                super.onVideoSizeChanged(videoSize)

                Timber.d("__P__  Player video size changed")
                callbacks?.onVideoSizeChanged(videoSize)
            }

            override fun onVolumeChanged(volume: Float) {
                super.onVolumeChanged(volume)

                callbacks?.onMutedChanged(volume == 0.0f)
            }
        })

        defaultCallbacks?.let { callbacks ->
            callbacks.playerView?.player = mPlayer
        }
    }

    private fun getMaxSupportedVideoSize(tolerance: Float = RESOLUTION_TOLERANCE): Pair<Int, Int> {
        val h264Info = MediaCodecUtil.getDecoderInfo(MimeTypes.VIDEO_H264, false, false)
        var maxWidth = h264Info?.capabilities?.videoCapabilities?.supportedWidths?.upper ?: 1920
        var maxHeight = h264Info?.capabilities?.videoCapabilities?.supportedHeights?.upper ?: 1080

        val hevcInfo = MediaCodecUtil.getDecoderInfo(MimeTypes.VIDEO_H265, false, false)
        hevcInfo?.capabilities?.videoCapabilities?.let { caps ->
            maxWidth = maxOf(maxWidth, caps.supportedWidths.upper ?: 0)
            maxHeight = maxOf(maxHeight, caps.supportedHeights.upper ?: 0)
        }

        return (maxWidth * tolerance).toInt() to (maxHeight * tolerance).toInt()
    }

    private fun containsAudioTrack(trackGroups: List<Tracks.Group>): Boolean {
        Timber.d("__P__  Player searching audio track")
        trackGroups.forEach { group ->
            val trackGroup = group.mediaTrackGroup
            for (i in 0 until trackGroup.length) {
                if (MimeTypes.isAudio(trackGroup.getFormat(i).sampleMimeType)) {
                    return true
                }
            }
        }
        return false
    }

    fun getPlayer(): ExoPlayer? = mPlayer

    override fun prepareMedia(mediaUrl: String?, from: Long, mediaDuration: Long, seekMediaTo: Long, doPlay: Boolean) {
        if (mediaUrl.isNullOrEmpty()) return

        Timber.d("Playing media: $mediaUrl")
        mPlayer?.setMediaItem(MediaItem.fromUri(mediaUrl.toUri()))
        mPlayer?.prepare()
        mPlayer?.playWhenReady = doPlay

        if (seekMediaTo > 0) {
            mPlayer?.seekTo(seekMediaTo)
        }
    }

    override fun play() { mPlayer?.play() }
    override fun pause() { mPlayer?.pause() }
    override fun stop() { mPlayer?.stop() }
    override fun seekTo(position: Long) { mPlayer?.seekTo(position) }
    override fun currentPosition(): Long = mPlayer?.currentPosition ?: INVALID_POSITION
    override fun mediaDuration(): Long = mPlayer?.duration ?: INVALID_DURATION
    override fun setPlaybackSpeed(speed: Float) { mPlayer?.playbackParameters = PlaybackParameters(speed) }
    override fun isReady(): Boolean = mPlayer?.playbackState == Player.STATE_READY
    override fun isPlaying(): Boolean = mPlayer?.isPlaying == true
    override fun isEnded(): Boolean = mPlayer?.playbackState == Player.STATE_ENDED
    override fun isIdle(): Boolean = mPlayer?.playbackState == Player.STATE_IDLE

    override fun releasePlayer() {
        stop()
        defaultCallbacks?.release()
        callbacks = null
        mPlayer?.release()
        mPlayer = null
    }

    companion object {
        const val RESOLUTION_TOLERANCE = 1.08f  // коэффициент допуска видео разрешения
    }
}

class DefaultCctvPlayerCallbacks(
    var playerView: PlayerView? = null,
    var progress: ProgressBar? = null,
    var mute: ImageView? = null,
    private val onPlayerError: (Exception) -> Unit,
) : BaseCCTVPlayer.Callbacks {

    private var canRenewToken = true

    override fun onPlayerStateReady(player: ExoPlayer) {
        progress?.visibility = View.GONE
        playerView?.alpha = 1.0f
        canRenewToken = true
        if (player.playWhenReady) {
            keepScreenOn(true)
        }
    }

    override fun onPlayerStateEnded(player: ExoPlayer) {
        progress?.visibility = View.GONE
        keepScreenOn(false)
    }

    override fun onPlayerStateBuffering(player: ExoPlayer) {
        progress?.visibility = View.VISIBLE
        playerView?.alpha = 0.0f
    }

    override fun onPlayerStateIdle() {
        progress?.visibility = View.GONE
        keepScreenOn(false)
    }

    override fun onPlayerError(exception: Exception) {
        progress?.visibility = View.GONE
        onPlayerError.invoke(exception)
    }

    override fun onAudioAvailabilityChanged(isAvailable: Boolean, player: ExoPlayer) {
        mute?.isVisible = isAvailable

        if (isAvailable) {
            player.volume = 0.0f
        }
    }

    override fun onMutedChanged(muted: Boolean) {
        mute?.isSelected = muted
    }
    
    private fun keepScreenOn(enabled: Boolean) {
        val window = (progress?.context as? Activity)?.window ?: return
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    fun release() {
        keepScreenOn(false)
        playerView?.player = null
        playerView = null
        progress = null
        mute = null
    }
}

