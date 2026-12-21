package com.sesameware.domain.interfaces

interface NotificationChannelManager {
    fun ensureSilentCallChannelId():String
    fun createNotificationChannel()

    companion object {
        const val CHANNEL_INBOX_ID = "channel_inbox"
    }
}