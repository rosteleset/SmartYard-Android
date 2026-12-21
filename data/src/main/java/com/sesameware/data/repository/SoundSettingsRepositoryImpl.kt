package com.sesameware.data.repository

import com.sesameware.data.prefs.SharedPreferenceStorage
import com.sesameware.data.prefs.StoredSound
import com.sesameware.data.prefs.StoredSoundType
import com.sesameware.domain.interfaces.SoundSettingsRepository
import com.sesameware.domain.model.sound.Sound

class SoundSettingsRepositoryImpl(
    private val prefsStorage: SharedPreferenceStorage,
) : SoundSettingsRepository {
    override fun isVibrationEnabled(isCall: Boolean): Boolean =
        if (isCall) prefsStorage.vibrateCalls else prefsStorage.vibrateNotifications

    override fun resetFailedPlayingSoundToDefault(isCall: Boolean) {
        val fallback = StoredSound(type = StoredSoundType.SYSTEM_DEFAULT)
        saveSound(fallback, isCall)
    }

    override fun getValidatedSound(isCall: Boolean): Sound {
        val sound = if (isCall) {
            prefsStorage.callSound
        } else {
            prefsStorage.notificationSound
        }

        // Keep the compatibility method name, but never probe providers or rewrite
        // the user's selection. Temporary playback failures belong to the player.
        return sound.toDomain(isCall)
    }

    override fun saveSound(newSound: Sound) =
        saveSound(StoredSound.fromDomain(newSound), newSound.isCall)

    private fun saveSound(newSound: StoredSound, isCall: Boolean) {
        if (isCall) {
            prefsStorage.callSound = newSound
        } else {
            prefsStorage.notificationSound = newSound
        }
    }
}