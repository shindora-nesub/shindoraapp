package com.example.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.example.R
import com.example.push.AndroidNotificationBridge
import com.example.ui.components.WebViewBottomBar
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "WebViewScreen"
private const val BASE_URL = "https://shindoranesub.my.id/"
private const val DEFAULT_ACCEPT_IMAGE =
    "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8"

// Host gambar lintas domain yang menolak header bawaan WebView (mis. X-Requested-With / Referer asing) dengan HTTP 406/403.
private val imageHeaderFallbackHosts: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply {
    add("tv-asahi.co.jp")
}

// Menyimpan indeks profil header yang berhasil (HTTP 200) per host agar request thumbnail berikutnya langsung cepat.
private val preferredImageProfileByHost = ConcurrentHashMap<String, Int>()

private data class ImageHeaderProfile(
    val accept: String,
    val refererMode: RefererMode
)

private enum class RefererMode {
    NONE,
    SAME_ORIGIN,
    ORIGINAL
}

private val IMAGE_HEADER_PROFILES = listOf(
    ImageHeaderProfile(accept = DEFAULT_ACCEPT_IMAGE, refererMode = RefererMode.NONE),
    ImageHeaderProfile(accept = "*/*", refererMode = RefererMode.NONE),
    ImageHeaderProfile(accept = "image/webp,image/apng,image/*,*/*;q=0.8", refererMode = RefererMode.SAME_ORIGIN),
    ImageHeaderProfile(accept = "*/*", refererMode = RefererMode.ORIGINAL)
)

private fun isImageUrl(url: String, requestHeaders: Map<String, String>?): Boolean {
    val accept = requestHeaders?.entries
        ?.firstOrNull { it.key.equals("Accept", ignoreCase = true) }
        ?.value
        ?.lowercase()
    if (accept != null && accept.contains("image/") && !accept.contains("text/html")) {
        return true
    }
    val cleanPath = url.substringBefore('?').substringBefore('#').lowercase()
    return cleanPath.endsWith(".jpg") ||
        cleanPath.endsWith(".jpeg") ||
        cleanPath.endsWith(".png") ||
        cleanPath.endsWith(".webp") ||
        cleanPath.endsWith(".gif") ||
        cleanPath.endsWith(".avif") ||
        cleanPath.endsWith(".svg") ||
        cleanPath.endsWith(".ico")
}

private fun matchesFallbackHost(host: String): Boolean {
    val lower = host.lowercase()
    return imageHeaderFallbackHosts.any { lower == it || lower.endsWith(".$it") }
}

private fun isFirstPartyHost(host: String): Boolean {
    val lower = host.lowercase()
    return lower == "shindoranesub.my.id" || lower.endsWith(".shindoranesub.my.id")
}

// Polyfill JS script yang diinjeksikan agar:
// 1. Skrip PushManager / Notification VAPID di website ShinDora berjalan tanpa error alert.
// 2. Memunculkan dialog sistem Android "Izinkan Notifikasi" saat website meminta izin.
// 3. Normalisasi gambar HTTP ke HTTPS serta meta upgrade-insecure-requests agar gambar/thumbnail tidak rusak.
private const val NOTIFICATION_AND_IMAGE_POLYFILL_JS = """
(function() {
    // 0. Keamanan Gambar & Normalisasi Subresource HTTP -> HTTPS
    try {
        if (!document.querySelector('meta[http-equiv="Content-Security-Policy"]')) {
            var cspMeta = document.createElement('meta');
            cspMeta.httpEquiv = 'Content-Security-Policy';
            cspMeta.content = 'upgrade-insecure-requests';
            if (document.head) document.head.appendChild(cspMeta);
        }
    } catch(e) {}

    // Otomatis normalisasi URL gambar yang berawalan http:// menjadi https://
    function normalizeAllImages() {
        try {
            var imgs = document.querySelectorAll('img[src^="http://"], img[data-src^="http://"], source[srcset^="http://"]');
            for (var i = 0; i < imgs.length; i++) {
                var el = imgs[i];
                if (el.src && el.src.indexOf('http://') === 0) {
                    el.src = 'https://' + el.src.substring(7);
                }
                if (el.getAttribute('data-src') && el.getAttribute('data-src').indexOf('http://') === 0) {
                    el.setAttribute('data-src', 'https://' + el.getAttribute('data-src').substring(7));
                }
            }
        } catch(e) {}
    }

    normalizeAllImages();
    if (window.MutationObserver && !window.__shindora_img_observed) {
        window.__shindora_img_observed = true;
        try {
            var observer = new MutationObserver(function() {
                normalizeAllImages();
            });
            observer.observe(document.documentElement, { childList: true, subtree: true });
        } catch(e) {}
    }

    if (window.__shindora_push_polyfilled) return;
    window.__shindora_push_polyfilled = true;

    // Helper untuk konversi array buffer / VAPID key
    function urlBase64ToUint8Array(base64String) {
        if (!base64String) return new Uint8Array([1, 2, 3, 4]);
        var padding = '='.repeat((4 - base64String.length % 4) % 4);
        var base64 = (base64String + padding).replace(/\-/g, '+').replace(/_/g, '/');
        try {
            var rawData = window.atob(base64);
            var outputArray = new Uint8Array(rawData.length);
            for (var i = 0; i < rawData.length; ++i) {
                outputArray[i] = rawData.charCodeAt(i);
            }
            return outputArray;
        } catch(e) {
            return new Uint8Array([1, 2, 3, 4]);
        }
    }

    // 1. Polyfill window.Notification
    if (typeof window.Notification === 'undefined') {
        window.Notification = function(title, options) {
            console.log('[AndroidPushBridge] Notification invoked:', title, options);
        };
    }
    
    // Sinkronkan permission dengan AndroidNotificationBridge
    try {
        Object.defineProperty(window.Notification, 'permission', {
            get: function() { 
                if (typeof AndroidNotificationBridge !== 'undefined' && AndroidNotificationBridge.getPermission) {
                    return AndroidNotificationBridge.getPermission();
                }
                return 'granted'; 
            },
            configurable: true
        });
    } catch(e) {}
    
    // Ketika website meminta izin notifikasi, picu dialog native Android POST_NOTIFICATIONS
    window.Notification.requestPermission = function(callback) {
        if (typeof AndroidNotificationBridge !== 'undefined' && AndroidNotificationBridge.requestPermissionFromWeb) {
            AndroidNotificationBridge.requestPermissionFromWeb();
        }
        return new Promise(function(resolve) {
            setTimeout(function() {
                var perm = 'granted';
                if (typeof AndroidNotificationBridge !== 'undefined' && AndroidNotificationBridge.getPermission) {
                    perm = AndroidNotificationBridge.getPermission();
                }
                if (typeof callback === 'function') callback(perm);
                resolve(perm);
            }, 300);
        });
    };

    // 2. Polyfill PushManager & PushSubscription untuk VAPID Web Push
    function FakePushSubscription(endpoint, appServerKey) {
        this.endpoint = endpoint || 'https://fcm.googleapis.com/fcm/send/shindora-native-app';
        this.expirationTime = null;
        this.options = { 
            userVisibleOnly: true, 
            applicationServerKey: appServerKey ? (typeof appServerKey === 'string' ? urlBase64ToUint8Array(appServerKey) : appServerKey) : null 
        };
    }
    FakePushSubscription.prototype.toJSON = function() {
        return {
            endpoint: this.endpoint,
            expirationTime: this.expirationTime,
            options: { userVisibleOnly: true },
            keys: {
                p256dh: 'BIcdPCZmFC9l9UivZ7avsx0-inl9NJfY6r78XoqD5nA-LqJC3PIZIW4BGZ_tKTnLjHcrYyR_H8Q6mOK-3sE9-FA',
                auth: 'AndroidNativeVapidAuthKey'
            }
        };
    };
    FakePushSubscription.prototype.getKey = function(name) {
        if (name === 'p256dh') {
            return urlBase64ToUint8Array('BIcdPCZmFC9l9UivZ7avsx0-inl9NJfY6r78XoqD5nA-LqJC3PIZIW4BGZ_tKTnLjHcrYyR_H8Q6mOK-3sE9-FA');
        }
        if (name === 'auth') {
            return urlBase64ToUint8Array('AndroidNativeVapidAuthKey');
        }
        return new Uint8Array([1, 2, 3, 4]);
    };
    FakePushSubscription.prototype.unsubscribe = function() {
        return Promise.resolve(true);
    };

    // 3. Pastikan PushManager terdefinisi di window dan di ServiceWorkerRegistration
    if (typeof window.PushManager === 'undefined') {
        window.PushManager = function() {};
    }

    var fakePushManager = {
        supportedContentEncodings: ['aes128gcm', 'aesgcm'],
        getSubscription: function() {
            var fcmToken = (typeof AndroidNotificationBridge !== 'undefined' && AndroidNotificationBridge.getFcmToken) ? AndroidNotificationBridge.getFcmToken() : '';
            var ep = fcmToken ? ('https://fcm.googleapis.com/fcm/send/' + fcmToken) : 'https://fcm.googleapis.com/fcm/send/shindora-native-app';
            return Promise.resolve(new FakePushSubscription(ep));
        },
        permissionState: function() {
            return Promise.resolve('granted');
        },
        subscribe: function(options) {
            // Picu izin native jika belum
            if (typeof AndroidNotificationBridge !== 'undefined' && AndroidNotificationBridge.requestPermissionFromWeb) {
                AndroidNotificationBridge.requestPermissionFromWeb();
            }

            var fcmToken = (typeof AndroidNotificationBridge !== 'undefined' && AndroidNotificationBridge.getFcmToken) ? AndroidNotificationBridge.getFcmToken() : '';
            var ep = fcmToken ? ('https://fcm.googleapis.com/fcm/send/' + fcmToken) : 'https://fcm.googleapis.com/fcm/send/shindora-native-app';
            var appServerKey = (options && options.applicationServerKey) ? options.applicationServerKey : null;
            var sub = new FakePushSubscription(ep, appServerKey);
            
            try {
                if (typeof AndroidNotificationBridge !== 'undefined' && AndroidNotificationBridge.registerPushSubscription) {
                    AndroidNotificationBridge.registerPushSubscription(JSON.stringify(sub.toJSON()));
                }
            } catch(e) {}
            
            return Promise.resolve(sub);
        }
    };

    if ('serviceWorker' in navigator) {
        if (navigator.serviceWorker.ready) {
            navigator.serviceWorker.ready.then(function(reg) {
                if (reg) {
                    reg.pushManager = fakePushManager;
                }
            }).catch(function() {});
        }
    }

    console.log('[AndroidPushBridge] VAPID Web Push & Image normalizer ready.');
})();
"""

/**
 * Mendeteksi penyedia CDN untuk tujuan pencatatan log debug terperinci.
 */
private fun identifyCdn(url: String): String {
    val lower = url.lowercase()
    return when {
        lower.contains("imagekit.io") -> "ImageKit"
        lower.contains("cloudflare") || lower.contains("cf-") -> "Cloudflare"
        lower.contains("vercel") || lower.contains("/_next/image") -> "Vercel / Next.js Image Optimizer"
        lower.contains("wp.com") || lower.contains("wordpress") -> "WordPress CDN"
        lower.contains("cloudinary") -> "Cloudinary"
        lower.contains("imgur") -> "Imgur"
        lower.contains("amazonaws") || lower.contains("s3.") -> "AWS S3 / CloudFront"
        lower.contains("googleusercontent") || lower.contains("blogger.com") || lower.contains("bp.blogspot.com") -> "Google / Blogger CDN"
        lower.contains("cdn") -> "Generic CDN"
        else -> "Origin / Direct Host"
    }
}

/**
 * Mengambil resource gambar/subresource yang dialihkan atau dinormalisasi dari HTTP ke HTTPS
 * dengan mengikuti redirect (hingga 5x), mempertahankan seluruh query parameter,
 * dan menggunakan header User-Agent Chrome modern.
 */
private fun buildCleanResponse(connection: HttpURLConnection, statusCode: Int): WebResourceResponse {
    var contentType = connection.contentType ?: "image/jpeg"
    var encoding = "UTF-8"
    if (contentType.contains(";")) {
        val parts = contentType.split(";")
        contentType = parts[0].trim()
        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.startsWith("charset=", ignoreCase = true)) {
                encoding = trimmed.substring("charset=".length).trim()
            }
        }
    }

    val skipHeaders = setOf(
        "content-encoding",
        "transfer-encoding",
        "content-length",
        "content-security-policy",
        "x-frame-options"
    )
    val responseHeaders = mutableMapOf<String, String>()
    for ((k, v) in connection.headerFields) {
        if (k != null && v.isNotEmpty() && !skipHeaders.contains(k.lowercase())) {
            responseHeaders[k] = v[0]
        }
    }
    responseHeaders.putIfAbsent("Access-Control-Allow-Origin", "*")
    val reasonPhrase = connection.responseMessage?.takeIf { it.isNotBlank() } ?: "OK"

    return WebResourceResponse(
        contentType,
        encoding,
        statusCode,
        reasonPhrase,
        responseHeaders,
        connection.inputStream
    )
}

/**
 * Mengambil resource gambar/subresource melalui HTTPS dengan header browser bersih
 * (tanpa X-Requested-With bawaan WebView) dan fallback profil Accept/Referer untuk
 * mengatasi error HTTP 406 Not Acceptable / 403 Hotlink pada host seperti tv-asahi.co.jp.
 */
private fun fetchResourceWithHttps(
    targetUrl: String,
    request: WebResourceRequest,
    userAgent: String,
    useHeaderFallback: Boolean = false
): WebResourceResponse? {
    val host = try {
        URI(targetUrl).host?.lowercase() ?: ""
    } catch (_: Exception) {
        ""
    }
    val originalReferer = request.requestHeaders?.entries
        ?.firstOrNull { it.key.equals("Referer", ignoreCase = true) }
        ?.value

    val profileOrder = if (useHeaderFallback) {
        val cachedIdx = preferredImageProfileByHost[host]
        val indices = IMAGE_HEADER_PROFILES.indices.toMutableList()
        if (cachedIdx != null && indices.remove(cachedIdx)) {
            indices.add(0, cachedIdx)
        }
        indices
    } else {
        listOf(0)
    }

    for (profileIdx in profileOrder) {
        val profile = IMAGE_HEADER_PROFILES[profileIdx]
        var shouldTryNextProfile = false

        try {
            var currentUrl = targetUrl
            var redirectCount = 0
            val maxRedirects = 5

            while (redirectCount < maxRedirects) {
                val urlObj = URL(currentUrl)
                val connection = urlObj.openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.requestMethod = request.method ?: "GET"

                if (useHeaderFallback) {
                    // Header browser bersih tanpa X-Requested-With / Origin / Sec-Fetch-*
                    connection.setRequestProperty("User-Agent", userAgent)
                    connection.setRequestProperty("Accept", profile.accept)
                    connection.setRequestProperty(
                        "Accept-Language",
                        "ja-JP,ja;q=0.9,id-ID;q=0.8,en-US;q=0.7,en;q=0.6"
                    )
                    when (profile.refererMode) {
                        RefererMode.NONE -> Unit
                        RefererMode.SAME_ORIGIN -> {
                            val currentHost = urlObj.host
                            if (!currentHost.isNullOrBlank()) {
                                connection.setRequestProperty("Referer", "https://$currentHost/")
                            }
                        }
                        RefererMode.ORIGINAL -> {
                            if (!originalReferer.isNullOrBlank()) {
                                connection.setRequestProperty("Referer", originalReferer)
                            } else {
                                connection.setRequestProperty("Referer", BASE_URL)
                            }
                        }
                    }
                } else {
                    // Salin header request yang relevan kecuali X-Requested-With
                    for ((key, value) in request.requestHeaders) {
                        when {
                            key.equals("X-Requested-With", ignoreCase = true) -> Unit
                            key.equals("User-Agent", ignoreCase = true) ->
                                connection.setRequestProperty(key, userAgent)
                            else -> connection.setRequestProperty(key, value)
                        }
                    }
                    if (connection.getRequestProperty("User-Agent").isNullOrBlank()) {
                        connection.setRequestProperty("User-Agent", userAgent)
                    }
                    if (connection.getRequestProperty("Accept").isNullOrBlank()) {
                        connection.setRequestProperty("Accept", DEFAULT_ACCEPT_IMAGE)
                    }
                }

                connection.connect()
                val statusCode = connection.responseCode

                if (statusCode in 300..399) {
                    val location = connection.getHeaderField("Location")
                    connection.disconnect()
                    if (!location.isNullOrBlank()) {
                        currentUrl = if (location.startsWith("http://") || location.startsWith("https://")) {
                            if (location.startsWith("http://")) "https://" + location.substring(7) else location
                        } else {
                            URI(currentUrl).resolve(location).toString()
                        }
                        redirectCount++
                        continue
                    }
                    break
                }

                if (statusCode in 200..299) {
                    if (useHeaderFallback && host.isNotBlank()) {
                        preferredImageProfileByHost[host] = profileIdx
                    }
                    return buildCleanResponse(connection, statusCode)
                }

                connection.disconnect()
                if (useHeaderFallback && (statusCode == 406 || statusCode == 403)) {
                    shouldTryNextProfile = true
                    break
                }

                Log.w(
                    TAG,
                    "fetchResourceWithHttps status HTTP $statusCode untuk: $currentUrl [CDN: ${identifyCdn(currentUrl)}]"
                )
                return null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mengambil subresource HTTPS: $targetUrl - ${e.message}")
            return null
        }

        if (!shouldTryNextProfile) {
            break
        }
    }
    return null
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewScreen(
    isVideoFullscreen: Boolean,
    pendingTargetUrl: String?,
    onTargetUrlConsumed: () -> Unit,
    onShowCustomView: (View, WebChromeClient.CustomViewCallback) -> Unit,
    onHideCustomView: () -> Unit,
    onOpenFileChooser: (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Boolean,
    onExitApp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var webViewInstance by remember { mutableStateOf<WebView?>(null) }
    var swipeRefreshInstance by remember { mutableStateOf<SwipeRefreshLayout?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var progress by remember { mutableFloatStateOf(0f) }
    var hasError by remember { mutableStateOf(false) }
    var lastBackPressTime by remember { mutableLongStateOf(0L) }
    var canGoBack by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf(BASE_URL) }
    var showExitDialog by remember { mutableStateOf(false) }

    val isHomePage = remember(currentUrl) {
        val normalized = currentUrl.trim().trimEnd('/').lowercase()
        normalized == BASE_URL.trimEnd('/').lowercase()
    }

    // Lifecycle cleaning pada WebView saat keluar / compose dispose
    DisposableEffect(Unit) {
        onDispose {
            webViewInstance?.apply {
                stopLoading()
                onPause()
            }
        }
    }

    // Saat notifikasi dengan URL episode tertentu diklik:
    LaunchedEffect(pendingTargetUrl, webViewInstance) {
        if (!pendingTargetUrl.isNullOrBlank() && webViewInstance != null) {
            Log.d(TAG, "Navigasi WebView ke URL target notifikasi: $pendingTargetUrl")
            webViewInstance?.loadUrl(pendingTargetUrl)
            onTargetUrlConsumed()
        }
    }

    // Penanganan gesture kembali (Back):
    // 1. Jika video sedang layar penuh -> tutup fullscreen
    // 2. Jika WebView ada riwayat sebelumnya -> navigasi mundur di web
    // 3. Jika di halaman awal -> tekan 2x untuk keluar
    BackHandler {
        if (isVideoFullscreen) {
            onHideCustomView()
            return@BackHandler
        }

        if (webViewInstance?.canGoBack() == true) {
            webViewInstance?.goBack()
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBackPressTime < 2000) {
                onExitApp()
            } else {
                lastBackPressTime = now
                Toast.makeText(context, context.getString(R.string.exit_prompt), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Layout WebView fullscreen dengan bilah navigasi bawah (Kembali & Beranda)
    // Bilah otomatis tersembunyi saat video layar penuh atau saat tampilan error offline muncul
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("fullscreen_webview_container")
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
        AndroidView(
            factory = { ctx ->
                // SwipeRefreshLayout untuk fitur "Tarik untuk Perbarui / Refresh WebView"
                SwipeRefreshLayout(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    // Palet warna spinner modern (Cyan & Indigo)
                    setColorSchemeColors(
                        android.graphics.Color.parseColor("#38BDF8"),
                        android.graphics.Color.parseColor("#818CF8")
                    )
                    setProgressBackgroundColorSchemeColor(android.graphics.Color.parseColor("#0F172A"))

                    // Hanya izinkan gesture refresh saat berada di posisi paling atas halaman (scrollY == 0)
                    setOnChildScrollUpCallback { _, _ ->
                        webViewInstance?.canScrollVertically(-1) ?: false
                    }

                    // Aksi perbarui WebView ketika ditarik
                    setOnRefreshListener {
                        Log.d(TAG, "Pull-to-refresh dipicu. Memperbarui halaman web...")
                        webViewInstance?.reload()
                    }

                    val webView = WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )

                        // 1. Akselerasi Perangkat Keras
                        setLayerType(View.LAYER_TYPE_HARDWARE, null)

                        // 2. Prioritas Proses Render (Android 8.0+) untuk kestabilan video streaming
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                        }

                        val defaultUa = settings.userAgentString
                        // Konfigurasi User-Agent Chrome modern tanpa penanda WebView (; wv & Version/X.X)
                        val cleanUa = defaultUa
                            .replace("; wv", "")
                            .replace(";wv", "")
                            .replace(Regex("Version/\\d+\\.\\d+\\s?"), "")
                        val finalUserAgent = if (cleanUa.contains("Chrome/")) {
                            cleanUa
                        } else {
                            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
                        }

                        settings.apply {
                            // Eksekusi Script & Penyimpanan
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true

                            // Akses Resource
                            allowFileAccess = true
                            allowContentAccess = true

                            // Pemuatan Gambar & Jaringan
                            loadsImagesAutomatically = true
                            blockNetworkImage = false
                            blockNetworkLoads = false

                            // Mixed Content Mode
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

                            // Tampilan & Zoom
                            loadWithOverviewMode = true
                            useWideViewPort = true
                            setSupportZoom(true)
                            builtInZoomControls = true
                            displayZoomControls = false

                            // Rendering Performance: Pra-raster di luar layar untuk scroll yang lebih mulus
                            setOffscreenPreRaster(true)

                            // Keamanan Safe Browsing di Android 8.0+
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                safeBrowsingEnabled = true
                            }

                            // Media & Window
                            mediaPlaybackRequiresUserGesture = false
                            javaScriptCanOpenWindowsAutomatically = true

                            // Cache & User Agent
                            cacheMode = WebSettings.LOAD_DEFAULT
                            userAgentString = finalUserAgent
                        }

                        // Pengaturan Cookie
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                        // Interface Bridge untuk Push Notification
                        addJavascriptInterface(
                            AndroidNotificationBridge(ctx, this),
                            AndroidNotificationBridge.INTERFACE_NAME
                        )

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = (newProgress / 100f).coerceIn(0f, 1f)
                                isLoading = newProgress < 100
                                canGoBack = view?.canGoBack() == true
                                view?.url?.let { if (it.isNotBlank()) currentUrl = it }
                                if (newProgress > 15) {
                                    view?.evaluateJavascript(NOTIFICATION_AND_IMAGE_POLYFILL_JS, null)
                                }
                            }

                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                if (consoleMessage != null) {
                                    val msg = consoleMessage.message()
                                    val level = consoleMessage.messageLevel()
                                    val sourceId = consoleMessage.sourceId()
                                    val line = consoleMessage.lineNumber()
                                    Log.d(TAG, "[Console][$level] $sourceId:$line -> $msg")
                                }
                                return super.onConsoleMessage(consoleMessage)
                            }

                            override fun onPermissionRequest(request: PermissionRequest?) {
                                try {
                                    request?.grant(request.resources)
                                } catch (e: Exception) {
                                    super.onPermissionRequest(request)
                                }
                            }

                            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                                onShowCustomView(view, callback)
                            }

                            override fun onHideCustomView() {
                                onHideCustomView()
                            }

                            override fun onShowFileChooser(
                                webView: WebView?,
                                filePathCallback: ValueCallback<Array<Uri>>?,
                                fileChooserParams: FileChooserParams?
                            ): Boolean {
                                return onOpenFileChooser(filePathCallback, fileChooserParams)
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                isLoading = true
                                hasError = false
                                canGoBack = view?.canGoBack() == true
                                if (!url.isNullOrBlank()) currentUrl = url
                                view?.evaluateJavascript(NOTIFICATION_AND_IMAGE_POLYFILL_JS, null)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                isLoading = false
                                swipeRefreshInstance?.isRefreshing = false
                                canGoBack = view?.canGoBack() == true
                                if (!url.isNullOrBlank()) currentUrl = url
                                CookieManager.getInstance().flush()
                                view?.evaluateJavascript(NOTIFICATION_AND_IMAGE_POLYFILL_JS, null)
                            }

                            override fun doUpdateVisitedHistory(
                                view: WebView?,
                                url: String?,
                                isReload: Boolean
                            ) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                canGoBack = view?.canGoBack() == true
                                if (!url.isNullOrBlank()) currentUrl = url
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                Log.w(TAG, "WebView RenderProcessGone! Melakukan recovery otomatis...")
                                swipeRefreshInstance?.isRefreshing = false
                                hasError = true
                                return true
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                if (request == null || request.isForMainFrame) return null
                                val url = request.url.toString()
                                val host = request.url.host?.lowercase() ?: ""
                                val method = request.method?.uppercase() ?: "GET"

                                // 1. Normalisasi subresource HTTP -> HTTPS
                                if (url.startsWith("http://", ignoreCase = true)) {
                                    val httpsUrl = "https://" + url.substring("http://".length)
                                    val useFallback = method == "GET" &&
                                        !isFirstPartyHost(host) &&
                                        isImageUrl(httpsUrl, request.requestHeaders)
                                    return fetchResourceWithHttps(
                                        targetUrl = httpsUrl,
                                        request = request,
                                        userAgent = finalUserAgent,
                                        useHeaderFallback = useFallback
                                    )
                                }

                                // 2. Atasi HTTP 406/403 pada gambar lintas domain (mis. tv-asahi.co.jp)
                                //    dengan mengirim ulang request tanpa header X-Requested-With / Referer asing
                                if (method == "GET" &&
                                    url.startsWith("https://", ignoreCase = true) &&
                                    host.isNotBlank() &&
                                    !isFirstPartyHost(host) &&
                                    matchesFallbackHost(host) &&
                                    isImageUrl(url, request.requestHeaders)
                                ) {
                                    return fetchResourceWithHttps(
                                        targetUrl = url,
                                        request = request,
                                        userAgent = finalUserAgent,
                                        useHeaderFallback = true
                                    )
                                }

                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                val reqUrl = request?.url?.toString() ?: "unknown"
                                val pageUrl = view?.url ?: "unknown"
                                val errDesc = error?.description?.toString() ?: "unknown error"
                                val errCode = error?.errorCode ?: -1
                                val isMain = request?.isForMainFrame == true
                                val cdn = identifyCdn(reqUrl)

                                Log.e(
                                    TAG,
                                    "[WebViewClient.onReceivedError] isMainFrame=$isMain | Page: $pageUrl | Failed URL: $reqUrl | CDN: $cdn | Code: $errCode | Desc: $errDesc"
                                )

                                if (isMain) {
                                    hasError = true
                                    isLoading = false
                                    swipeRefreshInstance?.isRefreshing = false
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?
                            ) {
                                val reqUrl = request?.url?.toString() ?: "unknown"
                                val host = request?.url?.host?.lowercase() ?: ""
                                val pageUrl = view?.url ?: "unknown"
                                val statusCode = errorResponse?.statusCode ?: -1
                                val reason = errorResponse?.reasonPhrase ?: "unknown"
                                val isMain = request?.isForMainFrame == true
                                val cdn = identifyCdn(reqUrl)

                                // Jika host gambar lintas domain menolak WebView dengan 406/403,
                                // daftarkan agar pemuatan berikutnya memakai header browser bersih.
                                if (!isMain &&
                                    (statusCode == 406 || statusCode == 403) &&
                                    host.isNotBlank() &&
                                    !isFirstPartyHost(host) &&
                                    isImageUrl(reqUrl, request?.requestHeaders)
                                ) {
                                    imageHeaderFallbackHosts.add(host)
                                }

                                val logMsg =
                                    "[WebViewClient.onReceivedHttpError] isMainFrame=$isMain | Page: $pageUrl | Failed URL: $reqUrl | CDN: $cdn | Status: $statusCode | Reason: $reason"
                                if (isMain) {
                                    Log.e(TAG, logMsg)
                                } else {
                                    Log.w(TAG, logMsg)
                                }
                            }

                            override fun onReceivedSslError(
                                view: WebView?,
                                handler: SslErrorHandler?,
                                error: SslError?
                            ) {
                                val reqUrl = error?.url ?: "unknown"
                                val pageUrl = view?.url ?: "unknown"
                                val primaryError = error?.primaryError ?: -1
                                val cdn = identifyCdn(reqUrl)

                                Log.e(
                                    TAG,
                                    "[WebViewClient.onReceivedSslError] Page: $pageUrl | Failed URL: $reqUrl | CDN: $cdn | SslError: $primaryError"
                                )
                                super.onReceivedSslError(view, handler, error)
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val url = request?.url?.toString() ?: return false
                                return handleExternalUrl(ctx, url, view)
                            }
                        }

                        setDownloadListener { url, _, _, _, _ ->
                            try {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                ctx.startActivity(intent)
                            } catch (_: Exception) {
                                Toast.makeText(ctx, "Gagal memulai unduhan", Toast.LENGTH_SHORT).show()
                            }
                        }

                        webViewInstance = this
                        val initialUrl = if (!pendingTargetUrl.isNullOrBlank()) {
                            Log.d(TAG, "Loading initial URL from pending notification: $pendingTargetUrl")
                            val url = pendingTargetUrl
                            onTargetUrlConsumed()
                            url
                        } else {
                            BASE_URL
                        }
                        loadUrl(initialUrl)
                    }

                    addView(webView)
                    swipeRefreshInstance = this
                }
            },
            update = { swipeRefresh ->
                // Nonaktifkan gesture tarik refresh saat video fullscreen agar tidak mengganggu kontrol video
                swipeRefresh.isEnabled = !isVideoFullscreen
            },
            modifier = Modifier.fillMaxSize()
        )

        // Indikator loading halus di bagian atas
        androidx.compose.animation.AnimatedVisibility(
            visible = isLoading && !isVideoFullscreen,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .testTag("loading_progress_indicator"),
                color = MaterialTheme.colorScheme.primary,
                trackColor = Color.Transparent
            )
        }

        // Tampilan Offline / Error jika halaman utama gagal dimuat
        if (hasError && !isVideoFullscreen) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("offline_error_view"),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WifiOff,
                            contentDescription = "Offline",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    Text(
                        text = stringResource(R.string.offline_title),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onBackground
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = stringResource(R.string.offline_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(28.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                hasError = false
                                webViewInstance?.loadUrl(BASE_URL)
                            },
                            modifier = Modifier.testTag("offline_home_button")
                        ) {
                            Icon(Icons.Rounded.Home, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.nav_home))
                        }

                        Button(
                            onClick = {
                                hasError = false
                                isLoading = true
                                webViewInstance?.reload()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.testTag("offline_retry_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.retry_button))
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    TextButton(
                        onClick = { showExitDialog = true },
                        modifier = Modifier.testTag("offline_exit_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ExitToApp,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.nav_exit))
                    }
                }
            }
        }
        }

        AnimatedVisibility(
            visible = !isVideoFullscreen && !hasError,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut()
        ) {
            WebViewBottomBar(
                canGoBack = canGoBack,
                isHome = isHomePage,
                onBackClick = {
                    if (webViewInstance?.canGoBack() == true) {
                        webViewInstance?.goBack()
                    }
                },
                onHomeClick = {
                    hasError = false
                    isLoading = true
                    webViewInstance?.loadUrl(BASE_URL)
                },
                onExitClick = {
                    showExitDialog = true
                }
            )
        }

        if (showExitDialog) {
            AlertDialog(
                onDismissRequest = { showExitDialog = false },
                icon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ExitToApp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                title = {
                    Text(text = stringResource(R.string.exit_dialog_title))
                },
                text = {
                    Text(text = stringResource(R.string.exit_dialog_message))
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showExitDialog = false
                            onExitApp()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier.testTag("exit_dialog_confirm_button")
                    ) {
                        Text(stringResource(R.string.exit_dialog_confirm))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showExitDialog = false },
                        modifier = Modifier.testTag("exit_dialog_cancel_button")
                    ) {
                        Text(stringResource(R.string.exit_dialog_cancel))
                    }
                },
                modifier = Modifier.testTag("exit_confirmation_dialog")
            )
        }
    }
}

private fun handleExternalUrl(context: Context, url: String, webView: WebView?): Boolean {
    val uri = Uri.parse(url)
    val scheme = uri.scheme?.lowercase() ?: ""

    if (scheme != "http" && scheme != "https") {
        try {
            val intent = if (url.startsWith("intent://")) {
                Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
            context.startActivity(intent)
            return true
        } catch (_: Exception) {
            try {
                if (url.startsWith("intent://")) {
                    val parsedIntent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    val fallbackUrl = parsedIntent.getStringExtra("browser_fallback_url")
                    if (!fallbackUrl.isNullOrEmpty()) {
                        webView?.loadUrl(fallbackUrl)
                        return true
                    }
                }
            } catch (_: Exception) {}
            return true
        }
    }
    return false
}
