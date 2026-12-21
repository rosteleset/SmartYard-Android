package com.sesameware.smartyard_oem.ui.call

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.sesameware.domain.interfaces.NotificationChannelManager
import com.sesameware.domain.interfaces.SoundSettingsRepository
import com.sesameware.domain.model.PushCallData
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.ui.buildCallNotification
import com.sesameware.smartyard_oem.ui.common.sound.toPlayableUri
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber

class CallRingingService : Service(), KoinComponent {

    private val soundSettingsRepo: SoundSettingsRepository by inject()
    private val callChannelManager: NotificationChannelManager by inject()
    private val callVibrator: CallVibrator by inject()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ringingJob: Job? = null
    private var isForegroundActive = false

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable {
        Timber.d("debug_dmm CallRingingService 30s timeout reached")
        stopSelfAndRingtone()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        @Suppress("DEPRECATION")
        val data = intent?.extras?.get(IncomingCallActivity.PUSH_DATA) as? PushCallData
        val notId = intent?.getIntExtra(IncomingCallActivity.NOTIFICATION_ID, -1) ?: -1

        val channelId = callChannelManager.ensureSilentCallChannelId()

        if (data == null || notId == -1) {
            Timber.w("debug_dmm CallRingingService started without valid data")
            // dummy for correct stopSelf on Android 8+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isForegroundActive) {
                val dummy = NotificationCompat.Builder(this, channelId)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .build()
                startForegroundCompat(FALLBACK_FOREGROUND_ID, dummy)
            }
            stopSelfAndRingtone()
            return START_NOT_STICKY
        }

        // 2. Сразу (синхронно!) поднимаем foreground-уведомление, чтобы не поймать 5-секундный таймаут системы
        val notification: Notification = buildCallNotification(
            context = this,
            data = data,
            notId = notId,
            channelId = channelId
        )
        startForegroundCompat(notId, notification)

        // 3. Read the saved selection on IO; the player handles temporary playback failures.
        ringingJob?.cancel()
        ringingJob = serviceScope.launch {
            val (soundUri, isVibrationEnabled) = withContext(Dispatchers.IO) {
                val validSound = soundSettingsRepo.getValidatedSound(isCall = true)
                val uri = validSound.toPlayableUri()
                val vibEnabled = soundSettingsRepo.isVibrationEnabled(true)
                uri to vibEnabled
            }

            callVibrator.start(isVibrationEnabled)

            CallRingtonePlayer.play(
                context = this@CallRingingService,
                soundUri = soundUri,
                onStoppedByUser = {
                    // Заглушили качелькой громкости или переключили в тихий режим — стопим и вибрацию
                    callVibrator.stop()
                }
            )
        }

        timeoutHandler.removeCallbacks(timeoutRunnable)
        timeoutHandler.postDelayed(timeoutRunnable, CALL_RING_TIMEOUT_MS)

        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notId: Int, notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        } else {
            0
        }
        ServiceCompat.startForeground(this, notId, notification, fgsType)
        isForegroundActive = true
    }

    override fun onTimeout(startId: Int) {
        Timber.w("debug_dmm CallRingingService system onTimeout")
        stopSelfAndRingtone()
    }

    override fun onDestroy() {
        cleanupRinging()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun stopSelfAndRingtone() {
        cleanupRinging()
        stopSelf()
    }

    private fun cleanupRinging() {
        timeoutHandler.removeCallbacksAndMessages(null)
        ringingJob?.cancel()
        ringingJob = null
        CallRingtonePlayer.stop()
        callVibrator.stop()
        if (isForegroundActive) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForegroundActive = false
        }
    }

    companion object : KoinComponent {
        private const val FALLBACK_FOREGROUND_ID = 999_001
        const val CALL_RING_TIMEOUT_MS = 30_000L

        private val soundSettingsRepo: SoundSettingsRepository by inject()
        private val callChannelManager: NotificationChannelManager by inject()
        private val callVibrator: CallVibrator by inject()
        private val fallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var fallbackJob: Job? = null

        @Volatile
        private var fallbackNotId: Int? = null

        @Synchronized
        fun start(context: Context, data: PushCallData, notId: Int) {
            cancelFallback(context)
            val intent = Intent(context, CallRingingService::class.java).apply {
                putExtra(IncomingCallActivity.PUSH_DATA, data)
                putExtra(IncomingCallActivity.NOTIFICATION_ID, notId)
            }
            try {
                fallbackNotId = null
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // Например, ForegroundServiceStartNotAllowedException на Android 12+
                Timber.e(e, "debug_dmm Failed to start CallRingingService, using fallback")
                fallbackNotId = notId

                val channelId = callChannelManager.ensureSilentCallChannelId()
                val notification = buildCallNotification(
                    context = context,
                    data = data,
                    notId = notId,
                    channelId = channelId
                )
                val nm = context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(notId, notification)

                val job = fallbackScope.launch(start = CoroutineStart.LAZY) {
                    val (soundUri, isVibrationEnabled) = withContext(Dispatchers.IO) {
                        val validSound = soundSettingsRepo.getValidatedSound(isCall = true)
                        validSound.toPlayableUri() to soundSettingsRepo.isVibrationEnabled(true)
                    }
                    synchronized(this@Companion) {
                        if (!isActive || fallbackNotId != notId) return@launch
                        callVibrator.start(isVibrationEnabled)
                        CallRingtonePlayer.play(
                            context = context.applicationContext,
                            soundUri = soundUri,
                            onStoppedByUser = { callVibrator.stop() }
                        )
                    }
                }
                fallbackJob = job
                job.start()
            }
        }

        @Synchronized
        fun stop(context: Context) {
            cancelFallback(context)
            CallRingtonePlayer.stop()
            callVibrator.stop()
            context.stopService(Intent(context, CallRingingService::class.java))
        }

        // Called under the companion lock, shared with fallback playback startup.
        private fun cancelFallback(context: Context) {
            fallbackJob?.cancel()
            fallbackJob = null
            fallbackNotId?.let { id ->
                CallRingtonePlayer.stop()
                callVibrator.stop()
                val nm = context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(id)
            }
            fallbackNotId = null
        }
    }
}