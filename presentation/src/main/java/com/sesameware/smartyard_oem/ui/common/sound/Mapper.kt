package com.sesameware.smartyard_oem.ui.common.sound

import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri
import com.sesameware.domain.model.sound.Sound
import com.sesameware.domain.model.sound.SoundType

    fun Sound.toPlayableUri(): Uri? = when (type) {
        SoundType.SILENT -> null
        SoundType.SYSTEM_DEFAULT -> if (this.isCall) {
            Settings.System.DEFAULT_RINGTONE_URI
        } else {
            Settings.System.DEFAULT_NOTIFICATION_URI
        }
        SoundType.CUSTOM -> uriString?.toUri()
    }

    fun Uri?.toSound(isCall: Boolean): Sound = when {
        this == null -> Sound(SoundType.SILENT, isCall = isCall)
        RingtoneManager.isDefault(this) -> Sound(SoundType.SYSTEM_DEFAULT, isCall = isCall)
        else -> Sound(SoundType.CUSTOM, this.toString(), isCall = isCall)
    }
