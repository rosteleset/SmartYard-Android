package com.sesameware.smartyard_oem.ui.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings

class CallVibrator(private val appContext: Context) {

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    fun isVibrationSupported(): Boolean = vibrator?.hasVibrator() == true

    fun start(isEnabled: Boolean = true) {
        if (!isEnabled) return
        val vib = vibrator?.takeIf { it.hasVibrator() } ?: return
        if (!shouldVibrateBySystemSettings()) return

        val pattern = longArrayOf(0L, 1000L, 1000L)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val effect = VibrationEffect.createWaveform(pattern, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // On Android 13+, USAGE_RINGTONE automatically respects system settings
                // for call vibration as well as "Do Not Disturb" mode.
                val attrs = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_RINGTONE)
                vib.vibrate(effect, attrs)
            } else {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                @Suppress("DEPRECATION")
                vib.vibrate(effect, attrs)
            }
        } else {
            @Suppress("DEPRECATION")
            vib.vibrate(pattern, 0)
        }
    }

    fun stop() {
        vibrator?.cancel()
    }

    private fun shouldVibrateBySystemSettings(): Boolean = when (audioManager.ringerMode) {
        AudioManager.RINGER_MODE_SILENT -> false
        AudioManager.RINGER_MODE_VIBRATE -> true
        else -> { // RINGER_MODE_NORMAL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Starting with Android 13, VIBRATE_WHEN_RINGING is deprecated:
                // the system itself performs the filtering via VibrationAttributes.USAGE_RINGTONE
                true
            } else {
                @Suppress("DEPRECATION")
                Settings.System.getInt(
                    appContext.contentResolver,
                    Settings.System.VIBRATE_WHEN_RINGING,
                    1
                ) == 1
            }
        }
    }
}