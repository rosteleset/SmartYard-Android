package com.sesameware.data.prefs

import com.google.gson.annotations.SerializedName
import com.sesameware.domain.model.sound.Sound
import com.sesameware.domain.model.sound.SoundType
import java.util.ArrayList

data class AddressOptions(
    @SerializedName("addresses")
    private val addresses: MutableMap<Int, AddressOption> = HashMap()
) {
    fun getOption(flatId: Int): AddressOption {
        @Suppress("UNNECESSARY_NOT_NULL_ASSERTION", "SENSELESS_COMPARISON")
        val map = if (addresses != null) addresses else HashMap()
        return map.getOrPut(flatId) { AddressOption() }
    }
}
data class AddressOption(
    @SerializedName("notifySoundUri")
    var notifySoundUri: String? = null,
    @SerializedName("isSpeaker")
    var isSpeaker: Boolean? = false
)

class NotificationData {
    private val callNotifications: MutableList<Int> = ArrayList()
    private val inboxNotifications: MutableList<Int> = ArrayList()

    private var lastId: Int = 5
    val currentCallId: Int = 1
    val currentInboxId: Int get() = inboxNotifications.lastOrNull() ?: lastId
    fun addCallNotification(pref: PreferenceStorage) {
        callNotifications.add(++lastId)
        pref.notificationData = this
    }
    fun addInboxNotification(pref: PreferenceStorage) {
        inboxNotifications.add(++lastId)
        pref.notificationData = this
    }
}

internal enum class StoredSoundType {
    @SerializedName("SILENT")
    SILENT,
    @SerializedName("SYSTEM_DEFAULT")
    SYSTEM_DEFAULT,
    @SerializedName("CUSTOM")
    CUSTOM;

    fun toDomain(): SoundType = when (this) {
        SILENT -> SoundType.SILENT
        SYSTEM_DEFAULT -> SoundType.SYSTEM_DEFAULT
        CUSTOM -> SoundType.CUSTOM
    }

    companion object {
        fun fromDomain(type: SoundType): StoredSoundType = when (type) {
            SoundType.SILENT -> SILENT
            SoundType.SYSTEM_DEFAULT -> SYSTEM_DEFAULT
            SoundType.CUSTOM -> CUSTOM
        }
    }
}

internal data class StoredSound(
    @SerializedName("type")
    val type: StoredSoundType = StoredSoundType.SYSTEM_DEFAULT,
    @SerializedName("uri")
    val uriString: String? = null
) {
    fun toDomain(isCall: Boolean): Sound = Sound(type.toDomain(), uriString, isCall)

    companion object {
        fun fromDomain(sound: Sound) =
            StoredSound(StoredSoundType.fromDomain(sound.type), sound.uriString)
    }
}