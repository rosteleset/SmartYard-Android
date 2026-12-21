package com.sesameware.smartyard_oem.ui.call

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sesameware.smartyard_oem.LinphoneService
import timber.log.Timber

class CallNotificationDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Timber.d("debug_dmm CallNotificationDismissReceiver onReceive")
        CallRingingService.stop(context)

        val notId = intent.getIntExtra(IncomingCallActivity.NOTIFICATION_ID, -1)
        if (notId != -1) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(notId)
        }

        LinphoneService.instance?.provider?.disconnect()
        LinphoneService.instance?.stopSelf()
    }
}