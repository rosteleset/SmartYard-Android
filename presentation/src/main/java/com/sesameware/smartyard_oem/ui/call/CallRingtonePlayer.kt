package com.sesameware.smartyard_oem.ui.call

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import timber.log.Timber

object CallRingtonePlayer {
    // constants are declared because similar ones from SDK AudioManager
    // are cut out during compilation and cannot be accessed (annotated with @hide)
    private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    private const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
    private const val EXTRA_VOLUME_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
    private const val EXTRA_PREV_VOLUME_VALUE = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"
    private const val VOLUME_CHANGE_GRACE_MS = 500L

    private var appContext: Context? = null
    private const val PREPARATION_TIMEOUT_MS = 1_800L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var session = 0L
    private var attempt: PlaybackAttempt? = null

    // Each attempt owns its player and serial worker. A blocked provider must not
    // block the main thread, stop(), or the separate system fallback worker.
    private class PlaybackAttempt(val session: Long, val isDefault: Boolean) {
        val thread = HandlerThread("CallRingtone-$session-${if (isDefault) "default" else "custom"}")
            .apply { start() }
        val handler = Handler(thread.looper)
        @Volatile var cancelled = false
        @Volatile var player: MediaPlayer? = null
        var timeout: Runnable? = null
    }
    private var isActive = false
    private var isFallbackAttempt = false
    private var playStartedAtMs = 0L
    private var initialRingerMode = AudioManager.RINGER_MODE_NORMAL

    private var onCustomSoundFailedCallback: (() -> Unit)? = null
    private var onStoppedByUserCallback: (() -> Unit)? = null

    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { }
    private var volumeReceiver: BroadcastReceiver? = null

    fun play(
        context: Context,
        soundUri: Uri?,
        onCustomSoundFailed: (() -> Unit)? = null,
        onStoppedByUser: (() -> Unit)? = null
    ) {
        synchronized(this) {
            if (isActive) return

            val ctx = context.applicationContext
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            initialRingerMode = am.ringerMode

            appContext = ctx
            audioManager = am
            onCustomSoundFailedCallback = onCustomSoundFailed
            onStoppedByUserCallback = onStoppedByUser
            isFallbackAttempt = soundUri?.let { RingtoneManager.isDefault(it) } == true
            playStartedAtMs = SystemClock.elapsedRealtime()
            isActive = true
            session++

            // Monitor user mute even when only the vibrator is active.
            registerVolumeReceiver(ctx)
            if (soundUri == null || initialRingerMode != AudioManager.RINGER_MODE_NORMAL) return

            requestAudioFocus(am)
            startMediaPlayerLocked(ctx, soundUri)
        }
    }

    private fun startMediaPlayerLocked(ctx: Context, soundUri: Uri) {
        val next = PlaybackAttempt(session, isFallbackAttempt)
        attempt = next
        // Bound both custom and default setup, including setDataSource itself.
        val timeout = Runnable {
            Timber.w("[RINGER] Ringtone preparation timed out")
            handlePlaybackFailure(next)
        }
        next.timeout = timeout
        mainHandler.postDelayed(timeout, PREPARATION_TIMEOUT_MS)
        next.handler.post {
            try {
                if (next.cancelled) return@post
                val mp = MediaPlayer()
                next.player = mp
                if (next.cancelled) return@post
                val attributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                mp.setAudioAttributes(attributes)
                mp.isLooping = true
                mp.setOnPreparedListener { preparedPlayer ->
                    mainHandler.post { onPrepared(next, preparedPlayer) }
                }
                mp.setOnErrorListener { failedPlayer, what, extra ->
                    Timber.e("[RINGER] MediaPlayer async error: what=$what, extra=$extra")
                    mainHandler.post { handlePlaybackFailure(next, failedPlayer) }
                    true
                }
                mp.setDataSource(ctx, soundUri)
                if (!next.cancelled) mp.prepareAsync()
            } catch (e: Exception) {
                Timber.e(e, "[RINGER] Failed to prepare ringtone for $soundUri")
                mainHandler.post { handlePlaybackFailure(next) }
            } finally {
                // Cancellation never interrupts provider access or releases a
                // player concurrently with setup. Its owner cleans up on return.
                if (next.cancelled) releaseAttemptOnWorker(next)
            }
        }
    }

    private fun isCurrentLocked(candidate: PlaybackAttempt): Boolean =
        isActive && session == candidate.session && attempt === candidate && !candidate.cancelled

    private fun onPrepared(candidate: PlaybackAttempt, preparedPlayer: MediaPlayer) {
        var failedCb: (() -> Unit)? = null
        synchronized(this) {
            if (!isCurrentLocked(candidate) || candidate.player !== preparedPlayer) return
            cancelTimeoutLocked(candidate)
            try {
                // Prepared callbacks are relayed from the serial owner: setup
                // has finished. Lifecycle/start are serialized on main, and the
                // short lifecycle lock prevents stop from racing this start.
                preparedPlayer.start()
            } catch (e: Exception) {
                Timber.e(e, "[RINGER] Failed to start prepared ringtone")
                failedCb = handlePlaybackFailureLocked(candidate)
            }
        }
        failedCb?.let { runCatching { it.invoke() } }
    }

    private fun handlePlaybackFailure(candidate: PlaybackAttempt, failedPlayer: MediaPlayer? = null) {
        val failedCb: (() -> Unit)?
        synchronized(this) {
            if (!isCurrentLocked(candidate) ||
                (failedPlayer != null && candidate.player !== failedPlayer)
            ) return
            failedCb = handlePlaybackFailureLocked(candidate)
        }
        failedCb?.let { runCatching { it.invoke() } }
    }

    private fun handlePlaybackFailureLocked(candidate: PlaybackAttempt): (() -> Unit)? {
        cancelAttemptLocked(candidate)
        attempt = null
        if (!candidate.isDefault) {
            isFallbackAttempt = true
            val failedCb = onCustomSoundFailedCallback
            onCustomSoundFailedCallback = null
            // At most custom + default per session. Never queue fallback behind
            // the cancelled custom attempt's potentially blocked setup.
            appContext?.let { startMediaPlayerLocked(it, Settings.System.DEFAULT_RINGTONE_URI) }
            return failedCb
        }
        stop()
        return null
    }

    private fun cancelTimeoutLocked(candidate: PlaybackAttempt) {
        candidate.timeout?.let { mainHandler.removeCallbacks(it) }
        candidate.timeout = null
    }

    private fun cancelAttemptLocked(candidate: PlaybackAttempt) {
        cancelTimeoutLocked(candidate)
        candidate.cancelled = true
        // No join, interrupt, reset or release on the caller's thread.
        candidate.handler.post { releaseAttemptOnWorker(candidate) }
    }

    private fun releaseAttemptOnWorker(candidate: PlaybackAttempt) {
        val mp = candidate.player
        candidate.player = null
        try {
            mp?.release()
        } catch (e: Exception) {
            Timber.w(e, "[RINGER] Error releasing MediaPlayer")
        } finally {
            candidate.thread.quitSafely()
        }
    }

    @Synchronized
    fun stop() {
        isActive = false
        isFallbackAttempt = false
        onCustomSoundFailedCallback = null
        onStoppedByUserCallback = null

        unregisterVolumeReceiver()
        attempt?.let { cancelAttemptLocked(it) }
        attempt = null

        abandonAudioFocus()
        appContext = null
    }

    private fun stopByUserMute() {
        val userMuteCb: (() -> Unit)?
        synchronized(this) {
            if (!isActive) return
            userMuteCb = onStoppedByUserCallback
            stop()
        }
        userMuteCb?.let { runCatching { it.invoke() } }
    }

    private fun registerVolumeReceiver(ctx: Context) {
        if (volumeReceiver != null) return

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                        val mode = intent.getIntExtra(
                            AudioManager.EXTRA_RINGER_MODE,
                            AudioManager.RINGER_MODE_NORMAL
                        )
                        // The initial sticky VIBRATE broadcast must not mute a
                        // vibration-only call. SILENT always stops it.
                        if (mode == AudioManager.RINGER_MODE_SILENT ||
                            (mode == AudioManager.RINGER_MODE_VIBRATE &&
                                initialRingerMode == AudioManager.RINGER_MODE_NORMAL)
                        ) {
                            stopByUserMute()
                        }
                    }
                    ACTION_VOLUME_CHANGED -> {
                        if (SystemClock.elapsedRealtime() - playStartedAtMs < VOLUME_CHANGE_GRACE_MS) {
                            return
                        }
                        val streamType = intent.getIntExtra(EXTRA_STREAM_TYPE, -1)
                        val newVol = intent.getIntExtra(EXTRA_VOLUME_VALUE, -1)
                        val prevVol = intent.getIntExtra(EXTRA_PREV_VOLUME_VALUE, -1)
                        if (streamType == AudioManager.STREAM_RING && newVol != -1 && newVol != prevVol) {
                            stopByUserMute()
                        }
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(ACTION_VOLUME_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
        }

        @SuppressLint("WrongConstant")
        ContextCompat.registerReceiver(
            ctx,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        volumeReceiver = receiver
    }

    private fun unregisterVolumeReceiver() {
        val ctx = appContext ?: return
        volumeReceiver?.let {
            try {
                ctx.unregisterReceiver(it)
            } catch (_: Exception) {
            } finally {
                volumeReceiver = null
            }
        }
    }

    private fun requestAudioFocus(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_RING,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            )
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(focusListener)
        }
        audioManager = null
    }
}