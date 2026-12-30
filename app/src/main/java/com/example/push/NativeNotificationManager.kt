package com.example.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object NativeNotificationManager {
    private const val TAG = "NativeNotification"

    // Requirement 12: Notification Channel ID: shindora_notifications, Name: ShinDora Nesub
    const val CHANNEL_ID = "shindora_notifications"
    const val CHANNEL_NAME = "ShinDora Nesub"
    const val CHANNEL_DESC = "Pemberitahuan episode anime terbaru dan update fansub"

    const val EXTRA_TARGET_URL = "target_url"

    // Endpoint HTTPS server ShinDora untuk sinkronisasi token FCM device
    private const val SERVER_TOKEN_ENDPOINT = "https://shindoranesub.my.id/api/fcm-token"

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, importance).apply {
                description = CHANNEL_DESC
                enableLights(true)
                enableVibration(true)
                setShowBadge(true)
            }
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
            Log.d(TAG, "Notification channel created: ID=$CHANNEL_ID, Name=$CHANNEL_NAME")
        }
    }

    /**
     * Tampilkan notifikasi native Android dengan title, body, optional target URL, dan optional gambar.
     */
    fun showNotification(
        context: Context,
        payload: PushNotificationPayload,
        notificationId: Int = (System.currentTimeMillis() % 100000).toInt()
    ) {
        Log.d(TAG, "notification diterima: title='${payload.title}', body='${payload.body}', url='${payload.url}'")

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!payload.url.isNullOrBlank()) {
                putExtra(EXTRA_TARGET_URL, payload.url)
            }
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        CoroutineScope(Dispatchers.Default).launch {
            val bitmap = payload.imageUrl?.let { downloadBitmap(it) }

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(payload.title)
                .setContentText(payload.body)
                .setStyle(
                    if (bitmap != null) {
                        NotificationCompat.BigPictureStyle()
                            .bigPicture(bitmap)
                            .setSummaryText(payload.body)
                    } else {
                        NotificationCompat.BigTextStyle().bigText(payload.body)
                    }
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)

            try {
                val notificationManager = NotificationManagerCompat.from(context)
                notificationManager.notify(notificationId, builder.build())
                Log.d(TAG, "Notifikasi berhasil ditampilkan dengan ID: $notificationId, target URL: ${payload.url}")
            } catch (e: SecurityException) {
                Log.e(TAG, "SecurityException saat menampilkan notifikasi (izin POST_NOTIFICATIONS belum diberikan): ${e.message}")
            } catch (e: Exception) {
                Log.e(TAG, "Error saat menampilkan notifikasi: ${e.message}", e)
            }
        }
    }

    private suspend fun downloadBitmap(imageUrl: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val url = URL(imageUrl)
            val connection = url.openConnection() as HttpURLConnection
            connection.doInput = true
            connection.connectTimeout = 7000
            connection.readTimeout = 7000
            connection.connect()
            val input = connection.inputStream
            BitmapFactory.decodeStream(input)
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mengunduh gambar notifikasi dari $imageUrl: ${e.message}")
            null
        }
    }

    /**
     * Simpan token FCM ke SharedPreferences lokal.
     */
    fun saveFcmToken(context: Context, token: String) {
        val prefs = context.getSharedPreferences("shindora_fcm_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("fcm_token", token).apply()
        Log.d(TAG, "FCM token berhasil disimpan secara lokal: $token")
    }

    /**
     * Dapatkan token FCM tersimpan.
     */
    fun getSavedFcmToken(context: Context): String? {
        val prefs = context.getSharedPreferences("shindora_fcm_prefs", Context.MODE_PRIVATE)
        return prefs.getString("fcm_token", null)
    }

    /**
     * Requirement 5 & 28: Kirim FCM token ke server ShinDora Nesub melalui HTTPS.
     */
    fun sendRegistrationTokenToServer(context: Context, token: String) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Log.d(TAG, "Mengirim token FCM ke server ShinDora ($SERVER_TOKEN_ENDPOINT)...")
                val url = URL(SERVER_TOKEN_ENDPOINT)
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("Accept", "application/json")
                conn.doOutput = true
                conn.connectTimeout = 10000
                conn.readTimeout = 10000

                val jsonPayload = JSONObject().apply {
                    put("token", token)
                    put("platform", "android")
                    put("app_id", "com.shindoranesub.app")
                    put("timestamp", System.currentTimeMillis())
                }

                OutputStreamWriter(conn.outputStream).use { writer ->
                    writer.write(jsonPayload.toString())
                    writer.flush()
                }

                val responseCode = conn.responseCode
                if (responseCode in 200..299) {
                    Log.d(TAG, "FCM registration token berhasil dikirim ke server (HTTP $responseCode)")
                } else {
                    Log.w(TAG, "Server merespons token registration dengan kode HTTP: $responseCode")
                }
                conn.disconnect()
            } catch (e: Exception) {
                // Jangan crash jika endpoint server belum online saat cold boot
                Log.w(TAG, "Info koneksi sinkronisasi token FCM ke server (akan dicoba kembali): ${e.message}")
            }
        }
    }
}
