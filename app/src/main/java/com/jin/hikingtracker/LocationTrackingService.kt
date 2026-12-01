package com.jin.hikingtracker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

data class TrackPt(
    val lat: Double,
    val lng: Double,
    val alt: Double?,
    val acc: Float,
    val ts: Long
)

object TrackRepository {
    private val pendingPoints = mutableListOf<TrackPt>()

    @Volatile
    var isTracking: Boolean = false

    @Volatile
    var isGpsListenerActive: Boolean = false

    @Volatile
    var totalDistanceMeters: Double = 0.0

    @Volatile
    var recordedCount: Int = 0

    @Synchronized
    fun addPoint(pt: TrackPt) {
        pendingPoints.add(pt)
    }

    @Synchronized
    fun consumePendingJson(): String {
        if (pendingPoints.isEmpty()) return "[]"
        val arr = JSONArray()
        for (p in pendingPoints) {
            val obj = JSONObject()
            obj.put("lat", p.lat)
            obj.put("lng", p.lng)
            if (p.alt != null) obj.put("alt", p.alt) else obj.put("alt", JSONObject.NULL)
            obj.put("acc", p.acc.toDouble())
            obj.put("ts", p.ts)
            arr.put(obj)
        }
        pendingPoints.clear()
        return arr.toString()
    }

    @Synchronized
    fun clearAll() {
        pendingPoints.clear()
        totalDistanceMeters = 0.0
        recordedCount = 0
    }
}

class LocationTrackingService : Service(), LocationListener {

    companion object {
        const val ACTION_START = "com.jin.hikingtracker.ACTION_START"
        const val ACTION_STOP = "com.jin.hikingtracker.ACTION_STOP"
        const val ACTION_RESET = "com.jin.hikingtracker.ACTION_RESET"
        private const val CHANNEL_ID = "hiking_gps_tracking_channel"
        private const val NOTIF_ID = 1001
    }

    private var locationManager: LocationManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastAcceptedLocation: Location? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTrackingInternal(clearData = false)
                return START_NOT_STICKY
            }
            ACTION_RESET -> {
                stopTrackingInternal(clearData = true)
                return START_NOT_STICKY
            }
            else -> {
                startTrackingInternal()
                return START_STICKY
            }
        }
    }

    private fun startTrackingInternal() {
        val notification = buildNotification("위성 GPS 수신 중 · 화면을 꺼도 경로가 기록됩니다")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            TrackRepository.isTracking = false
            TrackRepository.isGpsListenerActive = false
            stopSelf()
            return
        }

        TrackRepository.isTracking = true
        acquireWakeLock()
        requestGpsUpdates()
    }

    private fun stopTrackingInternal(clearData: Boolean) {
        TrackRepository.isTracking = false
        TrackRepository.isGpsListenerActive = false
        try {
            locationManager?.removeUpdates(this)
        } catch (_: Exception) {
        }
        releaseWakeLock()
        lastAcceptedLocation = null
        if (clearData) {
            TrackRepository.clearAll()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun requestGpsUpdates() {
        val hasFine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            TrackRepository.isGpsListenerActive = false
            return
        }

        try {
            locationManager?.removeUpdates(this)
            var registered = false
            if (locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true) {
                locationManager?.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    2000L,
                    2.0f,
                    this,
                    Looper.getMainLooper()
                )
                registered = true
            }
            if (locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true) {
                locationManager?.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    4000L,
                    4.0f,
                    this,
                    Looper.getMainLooper()
                )
                registered = true
            }
            TrackRepository.isGpsListenerActive = registered
        } catch (_: SecurityException) {
            TrackRepository.isGpsListenerActive = false
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!TrackRepository.isTracking) return
        if (location.latitude == 0.0 && location.longitude == 0.0) return

        val accuracy = if (location.hasAccuracy()) location.accuracy else 99f
        if (accuracy > 55f && TrackRepository.recordedCount > 0) return

        val prev = lastAcceptedLocation
        val dist = prev?.distanceTo(location) ?: 999f

        if (prev == null || dist >= 2.5f) {
            if (prev != null) {
                TrackRepository.totalDistanceMeters += dist.toDouble()
            }
            lastAcceptedLocation = location
            TrackRepository.recordedCount += 1

            val altVal = if (location.hasAltitude()) location.altitude else null
            val tsVal = if (location.time > 0L) location.time else System.currentTimeMillis()
            TrackRepository.addPoint(
                TrackPt(
                    lat = location.latitude,
                    lng = location.longitude,
                    alt = altVal,
                    acc = accuracy,
                    ts = tsVal
                )
            )

            val distInt = TrackRepository.totalDistanceMeters.toInt()
            val cnt = TrackRepository.recordedCount
            val accInt = accuracy.toInt()
            updateNotification("경로 기록 중 · 이동 ${distInt}m (${cnt}지점, 오차 ±${accInt}m)")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "HikingTracker::BackgroundGpsWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "등산 경로 백그라운드 기록",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "화면이 꺼진 상태에서도 GPS 등산 경로를 기록합니다."
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Hiking GPS 경로 기록 중")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        TrackRepository.isGpsListenerActive = false
        releaseWakeLock()
        try {
            locationManager?.removeUpdates(this)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
