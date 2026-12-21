package com.sesameware.smartyard_oem

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.bumptech.glide.Glide
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.sesameware.data.DataModule
import com.sesameware.data.prefs.PreferenceStorage
import com.sesameware.domain.interactors.AuthInteractor
import com.sesameware.domain.interactors.InboxInteractor
import com.sesameware.domain.interfaces.NotificationChannelManager
import com.sesameware.domain.interfaces.SoundSettingsRepository
import com.sesameware.domain.model.PushCallData
import com.sesameware.lib.toTimeStamp
import com.sesameware.smartyard_oem.ui.call.IncomingCallActivity.Companion.NOTIFICATION_ID
import com.sesameware.smartyard_oem.ui.common.sound.toPlayableUri
import com.sesameware.smartyard_oem.ui.main.MainActivity
import com.sesameware.smartyard_oem.ui.main.notification.NotificationFragment.Companion.BROADCAST_ACTION_NOTIF
import com.sesameware.smartyard_oem.ui.main.pay.PayAddressFragment.Companion.BROADCAST_PAY_UPDATE
import com.squareup.moshi.Moshi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import com.sesameware.smartyard_oem.ui.sendCallNotification
import com.sesameware.smartyard_oem.ui.sendEventNotification
import org.threeten.bp.Instant
import org.threeten.bp.LocalDateTime
import org.threeten.bp.ZoneId
import org.threeten.bp.format.DateTimeFormatter
import timber.log.Timber

class MessagingService : FirebaseMessagingService(), KoinComponent {
    private val preferenceStorage: PreferenceStorage by inject()
    private val mInteractor: AuthInteractor by inject()
    private val moshi: Moshi by inject()
    private val soundRepo: SoundSettingsRepository by inject()
    private val context: Context get() = this

    private val TAG = "notification"

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        Timber.tag(TAG).d("debug_dmm remoteMessage: from ${remoteMessage.from}; ttl = ${remoteMessage.ttl}")

        // Check if message contains a notification payload.
        remoteMessage.notification?.let {
            Timber.tag(TAG).d( "debug_dmm Message Notification Body: ${it.body}")
        }

        if (remoteMessage.data.isNotEmpty()) {
            handleNow(remoteMessage)
        }
    }

    private fun handleNow(remoteMessage: RemoteMessage) {
        remoteMessage.data.let { data: MutableMap<String, String> ->
            Timber.tag(TAG).d("debug_dmm push: $data")
            with(data) {
                val dataTitle = get("title")
                val dataBody = get("body")
                when {
                    get("action") == "newAddress" -> {
                        val intentBroadcast = Intent(MainActivity.BROADCAST_LIST_UPDATE)
                        LocalBroadcastManager.getInstance(context).sendBroadcast(intentBroadcast)

                        val messageId = get("messageId")
                        val messageType = "inbox"
                        val badge = get("badge")?.toInt()
                        val title = dataTitle ?: remoteMessage.notification?.title
                        val message = dataBody ?: remoteMessage.notification?.body

                        sendNotificationInbox(
                            messageId ?: "",
                            title ?: "",
                            message ?: "",
                            messageType,
                            badge ?: 0
                        )
                    }

                    containsKey("server") -> {
                        val json = JSONObject(data as Map<*, *>).toString()
                        Timber.tag(TAG).d("debug_dmm incoming call json: $json")
                        moshi.adapter(PushCallData::class.java).fromJson(json)?.let { msg ->
                            //если пришло значение в поле hash, то параметры pass, live, image игнорируются
                            //и вычисляются из hash
                            msg.hash?.let { hash ->
                                msg.pass = hash
                                msg.live = "${preferenceStorage.providerBaseUrl}call/live/${hash}"
                                msg.image = "${preferenceStorage.providerBaseUrl}call/camshot/${hash}"
                            }

                            //for test
                            /*if (msg.callerId == "Support") {
                                msg.videoToken = "123"
                                msg.videoStream = "https://fl4.lanta.me:8443/95594"
                                msg.videoServer = "flussonic"
                                msg.videoType = "webrtc"
                                msg.live = "${preferenceStorage.providerBaseUrl}call/live/123456"
                                msg.image = "${preferenceStorage.providerBaseUrl}call/camshot/123456"
                            }*/

                            notifyUserAboutIncomingCall(msg)
                        }
                    }

                    get("action") == "inbox" || get("action") == "videoReady" -> {
                        val messageId = get("messageId")
                        val messageType = "inbox"
                        val badge = get("badge")?.toInt()
                        val title = dataTitle ?: remoteMessage.notification?.title
                        val message = dataBody ?: remoteMessage.notification?.body

                        sendNotificationInbox(
                            messageId ?: "",
                            title ?: "",
                            message ?: "",
                            messageType,
                            badge ?: 0
                        )
                    }

                    get("action") == "paySuccess" -> {
                        val intentBroadcast = Intent(BROADCAST_PAY_UPDATE)
                        LocalBroadcastManager.getInstance(context).sendBroadcast(intentBroadcast)

                        val messageId = get("messageId")
                        val messageType = get("messageType")
                        val badge = get("badge")?.toInt()
                        val title = dataTitle ?: remoteMessage.notification?.title
                        val message = dataBody ?: remoteMessage.notification?.body

                        sendNotificationInbox(
                            messageId ?: "",
                            title ?: "",
                            message ?: "",
                            messageType ?: "",
                            badge ?: 0
                        )
                    }

                    get("action") == "chat" -> {
                        val badge = get("badge")?.toInt()
                        val title = dataTitle ?: remoteMessage.notification?.title
                        val message = dataBody ?: remoteMessage.notification?.body

                        sendNotificationInbox(
                            "",
                            title ?: "",
                            message ?: "",
                            "chat",
                            badge ?: 0,
                            true
                        )
                    }

                    get("action") == "paranoid" -> {
                        val title = dataTitle ?: remoteMessage.notification?.title
                        val body = dataBody ?: remoteMessage.notification?.body
                        var timestamp = LocalDateTime.now().toTimeStamp()
                        try {
                            timestamp = get("timestamp")?.toLong() ?: timestamp
                        } catch (_: Exception) {
                        }
                        val date = Instant.ofEpochSecond(timestamp).atZone(ZoneId.of(DataModule.serverTz)).toLocalDateTime().format(
                            DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm:ss")
                        )
                        val hash = get("hash")
                        var imageUrl = ""
                        hash?.let { hash ->
                            imageUrl = "${preferenceStorage.providerBaseUrl}call/camshot/${hash}"
                        }

                        notifyUserAboutEvent(title, body, date, imageUrl)
                    }

                    else -> {
                    }
                }
            }
        }
    }

    override fun onNewToken(token: String) {
        Timber.d("debug_dmm new fcm token: $token")
        preferenceStorage.pushToken = token

        if (preferenceStorage.authToken != null) {
            GlobalScope.launch {
                Timber.d("debug_dmm register fcm token: $token")
                mInteractor.registerPushToken(token, applicationContext.packageName)
                preferenceStorage.pushTokenRegistered = token
            }
        }
    }

    private fun sendNotificationInbox(
        messageId: String,
        title: String,
        message: String,
        messageType: String,
        badge: Int,
        isChat: Boolean = false,
        imageUrl: String = ""
    ) {
        var bitmap: Bitmap? = null
        val nullBitmap: Bitmap? = null
        if (imageUrl.isNotEmpty()) {
            bitmap = Glide.with(context)
                .asBitmap()
                .load(imageUrl)
                .error(nullBitmap)
                .submit()
                .get()
        }
        Timber.d("debug_dmm __Notification__ bitmap = $bitmap")
        preferenceStorage.notificationData.addInboxNotification(preferenceStorage)
        val notId = preferenceStorage.notificationData.currentInboxId

        val soundUri = soundRepo.getValidatedSound(isCall = false).toPlayableUri()
        Timber.d("debug_dmm soundUri: $soundUri")
        val vibrate = soundRepo.isVibrationEnabled(isCall = false)

        val intent = Intent(this, MainActivity::class.java)
        intent.action = Intent.ACTION_MAIN
        intent.addCategory(Intent.CATEGORY_LAUNCHER)
        intent.putExtra(NOTIFICATION_MESSAGE_ID, messageId)
        intent.putExtra(NOTIFICATION_MESSAGE_TYPE, TypeMessage.getTypeMessage(messageType))
        intent.putExtra(NOTIFICATION_ID, notId)

        val intentBroadcast = Intent(BROADCAST_ACTION_NOTIF)
        intentBroadcast.putExtra(NOTIFICATION_MESSAGE_ID, messageId)
        intentBroadcast.putExtra(NOTIFICATION_ID, notId)
        intentBroadcast.putExtra(NOTIFICATION_BADGE, badge)
        if (isChat) {
            intentBroadcast.putExtra(NOTIFICATION_CHAT, true)
        }

        LocalBroadcastManager.getInstance(this).sendBroadcast(intentBroadcast)

        val pendingIntent =
            PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        val notificationBuilder = NotificationCompat.Builder(
            this,
            NotificationChannelManager.CHANNEL_INBOX_ID
        ).setSmallIcon(R.drawable.ic_notification)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setColor(ContextCompat.getColor(context, R.color.brand))
            .setContentTitle(title)
            .setContentText(message)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setSound(soundUri)
            .apply {
                if (vibrate) setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            }

        bitmap?.let {bitmap ->
            notificationBuilder
                .setLargeIcon(bitmap)
                .setStyle(NotificationCompat.BigPictureStyle()
                    .bigPicture(bitmap)
                    .bigLargeIcon(nullBitmap))
        }

        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(notId, notificationBuilder.build())
    }

    companion object {
        const val NOTIFICATION_MESSAGE_ID = "messageId"
        const val NOTIFICATION_MESSAGE_TYPE = "messageType"
        const val NOTIFICATION_BADGE = "badge"
        const val NOTIFICATION_CHAT = "chat"
        const val CALL_STUN = "stun"
        const val CALL_STUN_TRANSPORT = "stn_transport"
        const val CALL_TURN_USERNAME = "turn_username"
        const val CALL_TURN_PASSWORD = "turn_password"
    }

    enum class TypeMessage {
        CHAT, INBOX, NO_DEFINE;

        companion object {
            fun getTypeMessage(type: String): TypeMessage {
                return when (type) {
                    "inbox" -> INBOX
                    "chat" -> CHAT
                    else -> NO_DEFINE
                }
            }
        }
    }

    private fun notifyUserAboutIncomingCall(data: PushCallData) {
        sendCallNotification(data, context, preferenceStorage)
    }

    private fun notifyUserAboutEvent(title: String?, body: String?, date: String, imageUrl: String?) {
        sendEventNotification(title, body, date, imageUrl, context, preferenceStorage)
    }
}
