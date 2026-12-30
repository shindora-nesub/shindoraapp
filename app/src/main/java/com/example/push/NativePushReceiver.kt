package com.example.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class NativePushReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "NativePushReceiver"
        const val ACTION_PUSH_NOTIFICATION = "com.shindoranesub.app.ACTION_PUSH_NOTIFICATION"
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
        const val EXTRA_URL = "url"
        const val EXTRA_IMAGE = "image"
    }

    override fun onReceive(context: Context, intent: Intent) {
        Log.d(TAG, "Broadcast received with action: ${intent.action}")

        if (intent.action == ACTION_PUSH_NOTIFICATION || intent.hasExtra(EXTRA_TITLE)) {
            val title = intent.getStringExtra(EXTRA_TITLE) ?: "ShinDora Nesub"
            val body = intent.getStringExtra(EXTRA_BODY) ?: "Ada episode atau pembaruan baru!"
            val url = intent.getStringExtra(EXTRA_URL)
            val image = intent.getStringExtra(EXTRA_IMAGE)

            Log.d(TAG, "Native push payload: title='$title', body='$body', url='$url', image='$image'")

            val payload = PushNotificationPayload(
                title = title,
                body = body,
                url = url,
                imageUrl = image
            )

            NativeNotificationManager.showNotification(context, payload)
        }
    }
}
