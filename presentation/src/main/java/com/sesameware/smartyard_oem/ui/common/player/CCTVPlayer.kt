package com.sesameware.smartyard_oem.ui.common.player

import android.content.Context
import android.net.Uri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.DefaultLoadControl
import com.google.android.exoplayer2.ExoPlaybackException
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.PlaybackParameters
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.Tracks
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector
import com.google.android.exoplayer2.upstream.HttpDataSource
import com.google.android.exoplayer2.util.MimeTypes
import com.google.android.exoplayer2.video.VideoSize
import com.sesameware.data.player.log.PlayerLogger
import androidx.core.net.toUri

abstract class BaseCCTVPlayer {
    open var isMuted: Boolean = true
    open var soundEnabled: Boolean = true
    abstract fun prepare()
    abstract fun play()
    abstract fun pause()
    abstract fun stop()
    abstract fun seekTo(position: Long)
    abstract fun seekToDefaultPosition()
    abstract fun setMediaSource(mediaSource: MediaSource, enableSound: Boolean = soundEnabled)
    abstract fun currentPosition(): Long
    abstract fun mediaDuration(): Long
    abstract fun setPlaybackSpeed(speed: Float)
    abstract fun isReady(): Boolean
    abstract fun isPlaying(): Boolean
    abstract fun isEnded(): Boolean
    abstract fun isIdle(): Boolean
    abstract fun prepareMedia(mediaUrl: String?, from: Long = INVALID_POSITION, mediaDuration: Long = INVALID_DURATION, seekMediaTo: Long = 0L, doPlay: Boolean = false, enableSound: Boolean)
    abstract fun releasePlayer()
    open var playWhenReady: Boolean = false

    interface Callbacks {
        fun onPlayerStateReady(player: DefaultCCTVPlayer) {}
        fun onPlayerStateEnded() {}
        fun onPlayerStateBuffering() {}
        fun onPlayerStateIdle() {}
        fun onPlayerError(exception: Exception) {}
        fun onRenderFirstFrame() {}
        fun onVideoSizeChanged(videoSize: VideoSize) {}
        fun onAudioAvailabilityChanged(isAvailable: Boolean) {}
        fun onAbrTrackChanged(resolution: String, bitrate: Int) {}
    }

    companion object {
        const val INVALID_POSITION = -1L
        const val INVALID_DURATION = -1L
    }
}

open class DefaultCCTVPlayer(
    private val context: Context,
    protected val callbacks: Callbacks? = null
) : BaseCCTVPlayer() {

    override var isMuted: Boolean = true
        set(value) {
            field = value
            mPlayer?.volume = if (value) 0.0f else 1.0f
            PlayerLogger.d("[EXO] Muted state changed to: $value")
        }

    override var soundEnabled: Boolean = true

    protected var mPlayer: ExoPlayer? = null

    override var playWhenReady: Boolean
        get() = mPlayer?.playWhenReady == true
        set(value) {
            mPlayer?.playWhenReady = value
        }

    init {
        createPlayer()
    }

    override fun prepare() {
        PlayerLogger.i("[EXO] Prepare called")
        mPlayer?.prepare()
    }

    override fun play() {
        PlayerLogger.i("[EXO] Play called")
        mPlayer?.play()
    }

    override fun pause() {
        PlayerLogger.i("[EXO] Pause called")
        mPlayer?.pause()
    }

    override fun stop() {
        PlayerLogger.i("[EXO] Stop called")
        mPlayer?.stop()
    }

    override fun seekTo(position: Long) {
        PlayerLogger.i("[EXO] SeekTo $position ms called")
        mPlayer?.seekTo(position)
    }

    override fun seekToDefaultPosition() {
        PlayerLogger.i("[EXO] SeekToDefaultPosition called")
        mPlayer?.seekToDefaultPosition()
    }

    override fun setMediaSource(mediaSource: MediaSource, enableSound: Boolean) {
        soundEnabled = enableSound
        isMuted = true
        PlayerLogger.i("[EXO] SetMediaSource called")
        mPlayer?.setMediaSource(mediaSource)
    }

    override fun currentPosition(): Long = mPlayer?.currentPosition ?: INVALID_POSITION
    override fun mediaDuration(): Long = mPlayer?.duration ?: INVALID_DURATION
    override fun setPlaybackSpeed(speed: Float) {
        mPlayer?.playbackParameters = PlaybackParameters(speed)
    }

    override fun isReady(): Boolean = mPlayer?.playbackState == Player.STATE_READY
    override fun isPlaying(): Boolean = mPlayer?.isPlaying == true
    override fun isEnded(): Boolean = mPlayer?.playbackState == Player.STATE_ENDED
    override fun isIdle(): Boolean = mPlayer?.playbackState == Player.STATE_IDLE

    override fun prepareMedia(
        mediaUrl: String?,
        from: Long,
        mediaDuration: Long,
        seekMediaTo: Long,
        doPlay: Boolean,
        enableSound: Boolean
    ) {
        if (mediaUrl.isNullOrBlank()) {
            PlayerLogger.w("[EXO] prepareMedia skipped: mediaUrl is null or blank")
            return
        }
        soundEnabled = enableSound
        isMuted = true
        PlayerLogger.d("[EXO] Preparing media")
        mPlayer?.setMediaItem(MediaItem.fromUri(mediaUrl.toUri()))
        mPlayer?.prepare()
        mPlayer?.playWhenReady = doPlay
        if (seekMediaTo > 0) {
            PlayerLogger.d("[EXO] Seeking to initial position: $seekMediaTo ms")
            mPlayer?.seekTo(seekMediaTo)
        }
    }

    override fun releasePlayer() {
        PlayerLogger.i("[EXO] Releasing EXO player")
        stop()
        mPlayer?.release()
        mPlayer = null
    }

    fun getPlayer(): ExoPlayer? = mPlayer

    protected open fun handlePlaybackFailure(error: PlaybackException): Boolean = false

    private fun createPlayer() {
        PlayerLogger.i("[EXO] createPlayer called")
        val trackSelector = DefaultTrackSelector(context)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1000, 50000, 500, 1000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        mPlayer = ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
//        if (BuildConfig.DEBUG) mPlayer?.addAnalyticsListener(EventLogger())

        mPlayer?.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                super.onPlaybackStateChanged(state)

                when (state) {
                    Player.STATE_READY -> {
                        PlayerLogger.d("[EXO] State: READY (Playing: ${mPlayer?.playWhenReady})")
                        callbacks?.onPlayerStateReady(this@DefaultCCTVPlayer)
                    }

                    Player.STATE_ENDED -> {
                        PlayerLogger.i("[EXO] State: ENDED")
                        callbacks?.onPlayerStateEnded()
                    }

                    Player.STATE_BUFFERING -> {
                        PlayerLogger.i("[EXO] State: BUFFERING...")
                        callbacks?.onPlayerStateBuffering()
                    }

                    Player.STATE_IDLE -> {
                        PlayerLogger.i("[EXO] State: IDLE")
                        callbacks?.onPlayerStateIdle()
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                super.onPlayerError(error)

                val cause = error.cause

                PlayerLogger.e(message = "[EXO] Player error: ${error.errorCodeName} (${error.errorCode})")
                var httpCause: Throwable? = cause
                while (httpCause != null) {
                    if (httpCause is HttpDataSource.InvalidResponseCodeException) {
                        PlayerLogger.e(message = "[EXO] HTTP response status: ${httpCause.responseCode}")
                        break
                    }
                    httpCause = httpCause.cause
                }

                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    PlayerLogger.e(message = "[EXO] BehindLiveWindowException! Player needs restart.")
                }

                if (!handlePlaybackFailure(error)) callbacks?.onPlayerError(error)
            }

            override fun onTracksChanged(tracks: Tracks) {
                super.onTracksChanged(tracks)

                val hasAudio = soundEnabled && containsAudioTrack(tracks.groups)
                PlayerLogger.d("[EXO] Tracks changed. Sound enabled: $soundEnabled" +
                        if (soundEnabled) " Audio available: $hasAudio" else "")
                callbacks?.onAudioAvailabilityChanged(hasAudio)

                tracks.groups.forEach { group ->
                    if (group.type == C.TRACK_TYPE_VIDEO && group.isSelected) {
                        for (i in 0 until group.length) {
                            if (group.isTrackSelected(i)) {
                                val format = group.getTrackFormat(i)
                                val resolution = "${format.width}x${format.height}"
                                val bitrate = format.bitrate
                                PlayerLogger.i("[EXO] ABR Video Track Selected: $resolution, Bitrate: ${bitrate / 1000} kbps")
                                callbacks?.onAbrTrackChanged(resolution, bitrate)
                            }
                        }
                    }
                }
            }

            override fun onRenderedFirstFrame() {
                super.onRenderedFirstFrame()
                PlayerLogger.d("[EXO] First frame rendered (TTFF)")
                callbacks?.onRenderFirstFrame()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                super.onVideoSizeChanged(videoSize)
                PlayerLogger.d("[EXO] Video size changed to: ${videoSize.width}x${videoSize.height}")
                callbacks?.onVideoSizeChanged(videoSize)
            }
        })
    }

    private fun containsAudioTrack(trackGroups: List<Tracks.Group>): Boolean {
        return trackGroups.any { group ->
            (0 until group.length).any { i ->
                MimeTypes.isAudio(group.getTrackFormat(i).sampleMimeType)
            }
        }
    }
}
