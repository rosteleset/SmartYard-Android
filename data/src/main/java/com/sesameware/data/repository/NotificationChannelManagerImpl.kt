package com.sesameware.data.repository

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.sesameware.data.R
import com.sesameware.data.prefs.SharedPreferenceStorage
import com.sesameware.domain.interfaces.NotificationChannelManager
import com.sesameware.domain.interfaces.NotificationChannelManager.Companion.CHANNEL_INBOX_ID
import timber.log.Timber

class NotificationChannelManagerImpl(
    private val appContext: Context,
    private val prefsStorage: SharedPreferenceStorage
) : NotificationChannelManager {
    private val notificationManager =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Synchronized
    override fun ensureSilentCallChannelId(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Timber.w("debug_dmm ensureSilentCallChannel CALLED FROM SDK VERSION ${Build.VERSION.SDK_INT}")
            return ""
        }

        // legacy cleanup
        notificationManager.deleteNotificationChannel(CHANNEL_CALLS_ID_OLD)
        notificationManager.deleteNotificationChannel(CHANNEL_CALLS_ID_OLD_2)

        val currentVersion = prefsStorage.callChannelVersion
        val currentId = buildChannelId(currentVersion)
        val existing = notificationManager.getNotificationChannel(currentId)

        if (existing == null) {
            // create if not exist
            createSilentCallChannel(currentId)
            return currentId
        }

        // respect user importance settings (compliance with android guidelines)
        if (existing.importance == NotificationManager.IMPORTANCE_NONE) {
            // recreate current for configuration change handling
            createSilentCallChannel(currentId)
            return currentId
        }

        // check call channel silence
        val userEnabledSound = existing.sound != null
        val userEnabledVibration = existing.shouldVibrate()
        if (!userEnabledSound && !userEnabledVibration) {
            // recreate current for configuration change handling
            createSilentCallChannel(currentId)
            return currentId
        }

        // channel in not silent, recreating with new channelId
        val newVersion = currentVersion + 1
        val newChannelId = buildChannelId(newVersion)
        // removing spoiled call channels
        notificationManager.notificationChannels
            .filter { it.id.startsWith(CALLS_PREFIX) && it.id != newChannelId }
            .forEach { notificationManager.deleteNotificationChannel(it.id) }

        prefsStorage.callChannelVersion = newVersion
        createSilentCallChannel(newChannelId)

        return newChannelId
    }

    override fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Timber.w("debug_dmm createNotificationChannel CALLED FROM SDK VERSION ${Build.VERSION.SDK_INT}")
            return
        }
        val channel = NotificationChannel(
            CHANNEL_INBOX_ID,
            appContext.getString(R.string.notification_channel_title),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            this.description = appContext.getString(R.string.notification_channel_description)
        }
        notificationManager.createNotificationChannel(channel)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun createSilentCallChannel(channelId: String) {
        val channel = NotificationChannel(
            channelId,
            appContext.getString(R.string.call_channel_title),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.call_channel_description)
            setSound(null, null)
            enableVibration(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL_CALLS_ID_OLD = "channel_calls"
        const val CHANNEL_CALLS_ID_OLD_2 = "channel_calls_new"
        const val CALLS_PREFIX = "intercom_calls_v"

        private fun buildChannelId(currentVersion: Int) = "$CALLS_PREFIX$currentVersion"
    }
}