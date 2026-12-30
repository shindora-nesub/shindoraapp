package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.push.NativeNotificationManager
import com.example.ui.screens.WebViewScreen
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {

  companion object {
    private const val TAG = "MainActivity"
  }

  private var customView: View? = null
  private var customViewCallback: WebChromeClient.CustomViewCallback? = null
  private var fullscreenContainer: FrameLayout? = null
  private var isVideoFullscreen by mutableStateOf(false)
  private var pendingTargetUrl by mutableStateOf<String?>(null)

  private var filePathCallback: ValueCallback<Array<Uri>>? = null
  private val fileChooserLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (filePathCallback != null) {
        val results =
          if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            if (data?.clipData != null) {
              val count = data.clipData!!.itemCount
              Array(count) { i -> data.clipData!!.getItemAt(i).uri }
            } else if (data?.data != null) {
              arrayOf(data.data!!)
            } else {
              null
            }
          } else {
            null
          }
        filePathCallback?.onReceiveValue(results)
        filePathCallback = null
      }
    }

  // Runtime POST_NOTIFICATIONS permission launcher for Android 13+
  private val notificationPermissionLauncher =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
      if (isGranted) {
        Log.d(TAG, "Izin POST_NOTIFICATIONS disetujui oleh pengguna")
      } else {
        Log.w(TAG, "Izin POST_NOTIFICATIONS ditolak oleh pengguna")
      }
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    // Setup True Immersive Fullscreen Mode
    WindowCompat.setDecorFitsSystemWindows(window, false)
    hideSystemBars()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      window.attributes.layoutInDisplayCutoutMode =
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    // Prepare overlay container for HTML5 fullscreen videos
    fullscreenContainer = FrameLayout(this).apply {
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
      visibility = View.GONE
      setBackgroundColor(android.graphics.Color.BLACK)
    }

    // Handle initial intent for notification click
    handleIntentForNotificationUrl(intent)

    // Meminta izin notifikasi langsung saat aplikasi diluncurkan
    triggerNotificationPermissionDialog()

    setContent {
      MyApplicationTheme {
        WebViewScreen(
          isVideoFullscreen = isVideoFullscreen,
          pendingTargetUrl = pendingTargetUrl,
          onTargetUrlConsumed = {
            pendingTargetUrl = null
          },
          onShowCustomView = { view, callback ->
            showFullscreenVideo(view, callback)
          },
          onHideCustomView = {
            hideFullscreenVideo()
          },
          onOpenFileChooser = { callback, params ->
            openFileChooser(callback, params)
          },
          onExitApp = {
            finish()
          },
          modifier = Modifier.fillMaxSize()
        )
      }
    }

    // Attach fullscreen container as top overlay in DecorView
    val decorView = window.decorView as? ViewGroup
    decorView?.addView(fullscreenContainer)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIntentForNotificationUrl(intent)
  }

  private fun handleIntentForNotificationUrl(intent: Intent?) {
    val targetUrl = intent?.getStringExtra(NativeNotificationManager.EXTRA_TARGET_URL)
    if (!targetUrl.isNullOrBlank()) {
      Log.d(TAG, "notification diklik! Target URL notification: $targetUrl")
      pendingTargetUrl = targetUrl
    }
  }

  fun hasNotificationPermission(): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.POST_NOTIFICATIONS
      ) == PackageManager.PERMISSION_GRANTED
    } else {
      true
    }
  }

  fun triggerNotificationPermissionDialog() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val currentPermission = ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.POST_NOTIFICATIONS
      )
      if (currentPermission == PackageManager.PERMISSION_GRANTED) {
        Log.d(TAG, "Izin POST_NOTIFICATIONS sudah aktif")
      } else {
        Log.d(TAG, "Memunculkan dialog sistem: Izinkan notifikasi POST_NOTIFICATIONS")
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    } else {
      Log.d(TAG, "Android < 13; POST_NOTIFICATIONS aktif secara otomatis")
    }
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) {
      hideSystemBars()
    }
  }

  override fun onResume() {
    super.onResume()
    hideSystemBars()
  }

  override fun onDestroy() {
    super.onDestroy()
    customView = null
    customViewCallback = null
    fullscreenContainer = null
  }

  private fun hideSystemBars() {
    val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
    windowInsetsController.systemBarsBehavior =
      WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
  }

  private fun showFullscreenVideo(view: View, callback: WebChromeClient.CustomViewCallback) {
    if (customView != null) {
      callback.onCustomViewHidden()
      return
    }

    customView = view
    customViewCallback = callback
    isVideoFullscreen = true

    fullscreenContainer?.let { container ->
      (view.parent as? ViewGroup)?.removeView(view)
      container.addView(
        view,
        ViewGroup.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.MATCH_PARENT
        )
      )
      container.visibility = View.VISIBLE
      container.bringToFront()
    }

    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    hideSystemBars()
  }

  private fun hideFullscreenVideo() {
    if (customView == null) return

    fullscreenContainer?.let { container ->
      container.visibility = View.GONE
      customView?.let { container.removeView(it) }
    }

    try {
      customViewCallback?.onCustomViewHidden()
    } catch (_: Exception) {}

    customView = null
    customViewCallback = null
    isVideoFullscreen = false

    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    hideSystemBars()
  }

  private fun openFileChooser(
    callback: ValueCallback<Array<Uri>>?,
    params: WebChromeClient.FileChooserParams?
  ): Boolean {
    filePathCallback?.onReceiveValue(null)
    filePathCallback = callback

    val intent =
      try {
        params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
          addCategory(Intent.CATEGORY_OPENABLE)
          type = "*/*"
        }
      } catch (_: Exception) {
        Intent(Intent.ACTION_GET_CONTENT).apply {
          addCategory(Intent.CATEGORY_OPENABLE)
          type = "*/*"
        }
      }

    return try {
      fileChooserLauncher.launch(intent)
      true
    } catch (_: Exception) {
      filePathCallback = null
      false
    }
  }
}
