package com.example

import android.app.Application
import android.util.Log
import com.example.push.NativeNotificationManager
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

class ShinDoraApp : Application() {
    companion object {
        private const val TAG = "ShinDoraApp"
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Inisialisasi ShinDoraApp dan Notification Channel...")
        
        // Buat Notification Channel (ID: shindora_notifications, Name: ShinDora Nesub)
        NativeNotificationManager.createNotificationChannel(this)

        // Inisialisasi Firebase jika konfigurasi google-services tersedia
        try {
            FirebaseApp.initializeApp(this)
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val token = task.result
                    Log.d(TAG, "FCM token berhasil didapat: $token")
                    NativeNotificationManager.saveFcmToken(this, token)
                    NativeNotificationManager.sendRegistrationTokenToServer(this, token)
                } else {
                    Log.w(TAG, "Gagal mengambil FCM registration token: ${task.exception?.message}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Catatan inisialisasi Firebase: ${e.message}")
        }
    }
}
