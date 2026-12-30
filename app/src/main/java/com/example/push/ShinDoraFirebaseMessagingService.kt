package com.example.push

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class ShinDoraFirebaseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val TAG = "ShinDoraFCMService"
    }

    /**
     * Dipanggil setiap kali Firebase memperbarui atau mengenerate FCM registration token baru.
     */
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token berhasil didapat / FCM token berubah: $token")
        
        // Simpan token secara lokal
        NativeNotificationManager.saveFcmToken(this, token)

        // Kirim token ke server ShinDora Nesub melalui HTTPS
        NativeNotificationManager.sendRegistrationTokenToServer(this, token)
    }

    /**
     * Dipanggil ketika payload pesan push FCM diterima baik saat foreground maupun background.
     * Mendukung data payload dan notification payload:
     * {
     *   "title": "Episode Baru",
     *   "body": "Doraemon Episode 896 sudah tersedia",
     *   "url": "https://shindoranesub.my.id/episode/896",
     *   "image": "https://..."
     * }
     */
    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        Log.d(TAG, "notification diterima dari FCM (From: ${remoteMessage.from})")

        val data = remoteMessage.data
        val notification = remoteMessage.notification

        // Prioritas data payload, fallback ke notification payload bawaan
        val title = data["title"]
            ?: notification?.title
            ?: "ShinDora Nesub"

        val body = data["body"]
            ?: notification?.body
            ?: "Episode baru sudah tersedia di ShinDora Nesub!"

        val url = data["url"]
            ?: notification?.link?.toString()

        val imageUrl = data["image"]
            ?: data["imageUrl"]
            ?: notification?.imageUrl?.toString()

        Log.d(TAG, "FCM parsed payload: title='$title', body='$body', url='$url', image='$imageUrl'")

        val payload = PushNotificationPayload(
            title = title,
            body = body,
            url = url,
            imageUrl = imageUrl
        )

        NativeNotificationManager.showNotification(applicationContext, payload)
    }
}
