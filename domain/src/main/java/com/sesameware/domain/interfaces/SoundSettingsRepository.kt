package com.sesameware.domain.interfaces

import com.sesameware.domain.model.sound.Sound

interface SoundSettingsRepository {
    fun getValidatedSound(isCall: Boolean): Sound
    fun saveSound(newSound: Sound)
    fun isVibrationEnabled(isCall: Boolean): Boolean
    fun resetFailedPlayingSoundToDefault(isCall: Boolean)
}