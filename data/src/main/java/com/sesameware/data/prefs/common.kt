package com.sesameware.data.prefs

import com.google.gson.annotations.SerializedName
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
