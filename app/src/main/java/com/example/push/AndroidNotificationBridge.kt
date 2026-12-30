package com.example.push

import android.app.Activity
import android.content.Context
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import com.example.MainActivity
import org.json.JSONObject

/**
 * JavaScript Interface yang diinjeksikan ke WebView agar website ShinDora Nesub:
 * 1. Mendeteksi bahwa Push Notification dan VAPID didukung penuh.
 * 2. Memicu dialog sistem "Izinkan Notifikasi" (POST_NOTIFICATIONS) langsung saat tombol web ditekan.
 * 3. Mengirimkan atau menerima PushSubscription dan FCM token.
 */
class AndroidNotificationBridge(
    private val context: Context,
    private val webView: WebView?
) {
    companion object {
        private const val TAG = "NotificationBridge"
        const val INTERFACE_NAME = "AndroidNotificationBridge"
    }

    @JavascriptInterface
    fun isSupported(): Boolean = true

    @JavascriptInterface
    fun getPermission(): String {
        return if (context is MainActivity) {
            if (context.hasNotificationPermission()) "granted" else "default"
        } else {
            "granted"
        }
    }

    @JavascriptInterface
    fun requestPermissionFromWeb() {
        Log.d(TAG, "Website memicu permintaan izin notifikasi!")
        if (context is MainActivity) {
            context.runOnUiThread {
                context.triggerNotificationPermissionDialog()
            }
        }
    }

    @JavascriptInterface
    fun getFcmToken(): String {
        val token = NativeNotificationManager.getSavedFcmToken(context) ?: ""
        Log.d(TAG, "Website mengambil token FCM via bridge: $token")
        return token
    }

    @JavascriptInterface
    fun registerPushSubscription(subscriptionJson: String) {
        Log.d(TAG, "Website mendaftarkan push subscription via bridge: $subscriptionJson")
        try {
            val json = JSONObject(subscriptionJson)
            val endpoint = json.optString("endpoint")
            Log.d(TAG, "Endpoint subscription diterima: $endpoint")
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mem-parse subscription JSON: ${e.message}")
        }
    }

    @JavascriptInterface
    fun showToast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
