package com.jin.hikingtracker

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_INITIAL_PERMS = 101
        private const val REQ_BG_LOCATION = 102
        private const val REQ_FILE_CHOOSER = 103
    }

    private lateinit var webView: WebView
    private var bgPromptShown = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.setGeolocationEnabled(true)
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                webView.evaluateJavascript("if (window.onNativeReady) window.onNativeReady();", null)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowOrigin(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                return try {
                    startActivityForResult(Intent.createChooser(intent, "방위 판별할 사진 선택"), REQ_FILE_CHOOSER)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        requestInitialPermissions()
        webView.loadUrl("file:///android_asset/index.html")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE_CHOOSER) {
            val results: Array<Uri>? = if (resultCode == Activity.RESULT_OK && data?.data != null) {
                arrayOf(data.data!!)
            } else {
                null
            }
            filePathCallback?.onReceiveValue(results)
            filePathCallback = null
        }
    }

    override fun onResume() {
        super.onResume()
        webView.evaluateJavascript("if (window.syncBackgroundTrack) window.syncBackgroundTrack();", null)
        webView.evaluateJavascript("if (window.onNativeReady) window.onNativeReady();", null)
    }

    private fun requestInitialPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQ_INITIAL_PERMS)
        } else {
            checkAndRequestBackgroundLocation()
        }
    }

    private fun checkAndRequestBackgroundLocation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted) return

        val bgGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!bgGranted && !bgPromptShown) {
            bgPromptShown = true
            AlertDialog.Builder(this)
                .setTitle("화면 꺼짐 중 경로 기록 권한")
                .setMessage("산행 중 스마트폰 화면을 꺼도 등산 경로가 끊기지 않고 기록되려면 위치 권한을 '항상 허용'으로 설정해 주세요.")
                .setPositiveButton("권한 설정") { _, _ ->
                    ActivityCompat.requestPermissions(
                        this,
                        arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                        REQ_BG_LOCATION
                    )
                }
                .setNegativeButton("나중에", null)
                .show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_INITIAL_PERMS) {
            webView.reload()
            checkAndRequestBackgroundLocation()
        }
        webView.evaluateJavascript("if (window.onNativeReady) window.onNativeReady();", null)
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun startTracking() {
            runOnUiThread {
                val intent = Intent(this@MainActivity, LocationTrackingService::class.java).apply {
                    action = LocationTrackingService.ACTION_START
                }
                ContextCompat.startForegroundService(this@MainActivity, intent)
            }
        }

        @JavascriptInterface
        fun stopTracking() {
            runOnUiThread {
                val intent = Intent(this@MainActivity, LocationTrackingService::class.java).apply {
                    action = LocationTrackingService.ACTION_STOP
                }
                startService(intent)
            }
        }

        @JavascriptInterface
        fun resetTracking() {
            runOnUiThread {
                val intent = Intent(this@MainActivity, LocationTrackingService::class.java).apply {
                    action = LocationTrackingService.ACTION_RESET
                }
                startService(intent)
            }
        }

        @JavascriptInterface
        fun consumePendingPoints(): String {
            return TrackRepository.consumePendingJson()
        }

        @JavascriptInterface
        fun isBackgroundTracking(): Boolean {
            return TrackRepository.isTracking
        }

        @JavascriptInterface
        fun getServiceStatusJson(): String {
            val hasFine = ContextCompat.checkSelfPermission(
                this@MainActivity,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val hasBg = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                true
            } else {
                ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.ACCESS_BACKGROUND_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
            }
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val batteryUnrestricted = pm.isIgnoringBatteryOptimizations(packageName)

            val obj = JSONObject()
            obj.put("bridgeConnected", true)
            obj.put("isTracking", TrackRepository.isTracking)
            obj.put("gpsListenerActive", TrackRepository.isGpsListenerActive)
            obj.put("hasFine", hasFine)
            obj.put("hasBg", hasBg)
            obj.put("batteryUnrestricted", batteryUnrestricted)
            obj.put("nativePointCount", TrackRepository.recordedCount)
            return obj.toString()
        }

        @SuppressLint("BatteryLife")
        @JavascriptInterface
        fun requestBatteryUnrestricted() {
            runOnUiThread {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", packageName, null)
                    }
                    startActivity(fallback)
                }
            }
        }

        @JavascriptInterface
        fun requestAlwaysAllowLocation() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                        REQ_BG_LOCATION
                    )
                }
            }
        }

        @JavascriptInterface
        fun setKeepScreenOn(keepOn: Boolean) {
            runOnUiThread {
                if (keepOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }
}
