package io.fleetbase.navigator.location

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import io.fleetbase.navigator.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class LocationForegroundService : Service() {

    companion object {
        private const val TAG = "NvanLocationService"
        private const val CHANNEL_ID = "nvan_location_channel"
        private const val NOTIFICATION_ID = 94021
        private const val PREFS_NAME = "nvan_location_prefs"
        private const val KEY_IS_TRACKING = "is_tracking"
        private const val KEY_HOST = "host"
        private const val KEY_NAMESPACE = "namespace"
        private const val KEY_DRIVER_ID = "driver_id"
        private const val KEY_DEVICE_UID = "device_uid"
        private const val KEY_TOKEN = "token"
        private const val KEY_OFFLINE_QUEUE = "offline_queue"

        private const val MAX_QUEUE_SIZE = 500
        private const val MOVING_INTERVAL_MS = 15_000L
        private const val MOVING_MIN_INTERVAL_MS = 10_000L
        private const val MOVING_MIN_DISTANCE_M = 10f
        private const val STATIONARY_INTERVAL_MS = 60_000L
        private const val STATIONARY_MIN_INTERVAL_MS = 30_000L
        private const val STATIONARY_SPEED_THRESHOLD_MPS = 1.0f
        private const val STATIONARY_FIXES_THRESHOLD = 3

        const val ACTION_START = "io.fleetbase.navigator.location.START"
        const val ACTION_STOP = "io.fleetbase.navigator.location.STOP"
        const val ACTION_UPDATE_CONFIG = "io.fleetbase.navigator.location.UPDATE_CONFIG"

        const val EXTRA_HOST = "host"
        const val EXTRA_NAMESPACE = "namespace"
        const val EXTRA_DRIVER_ID = "driver_id"
        const val EXTRA_DEVICE_UID = "device_uid"
        const val EXTRA_TOKEN = "token"

        private val listeners = CopyOnWriteArrayList<(Location) -> Unit>()

        fun addLocationListener(listener: (Location) -> Unit) {
            listeners.addIfAbsent(listener)
        }

        fun removeLocationListener(listener: (Location) -> Unit) {
            listeners.remove(listener)
        }

        @Volatile
        var lastKnownLocation: Location? = null
            private set

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var wakeLock: PowerManager.WakeLock? = null
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val queueLock = Any()

    private var isStationaryMode = false
    private var consecutiveStationaryCount = 0
    private var locationUpdatesActive = false

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            lastKnownLocation = location

            for (listener in listeners) {
                try {
                    listener(location)
                } catch (e: Exception) {
                    Log.w(TAG, "Listener error", e)
                }
            }

            adjustPollingRate(location)
            enqueueAndUpload(location)
        }
    }

    override fun onCreate() {
        super.onCreate()
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        if (action == ACTION_STOP) {
            prefs.edit().putBoolean(KEY_IS_TRACKING, false).apply()
            stopLocationUpdates()
            releaseWakeLock()
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent != null && (action == ACTION_START || action == ACTION_UPDATE_CONFIG)) {
            val editor = prefs.edit()
            intent.getStringExtra(EXTRA_HOST)?.let { editor.putString(KEY_HOST, it) }
            intent.getStringExtra(EXTRA_NAMESPACE)?.let { editor.putString(KEY_NAMESPACE, it) }
            intent.getStringExtra(EXTRA_DRIVER_ID)?.let { editor.putString(KEY_DRIVER_ID, it) }
            intent.getStringExtra(EXTRA_DEVICE_UID)?.let { editor.putString(KEY_DEVICE_UID, it) }
            intent.getStringExtra(EXTRA_TOKEN)?.let { editor.putString(KEY_TOKEN, it) }
            if (action == ACTION_START) {
                editor.putBoolean(KEY_IS_TRACKING, true)
            }
            editor.apply()
        }

        val shouldTrack = prefs.getBoolean(KEY_IS_TRACKING, false)
        if (!shouldTrack && action != ACTION_START) {
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startForegroundNotification()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to promote LocationForegroundService to foreground", t)
            prefs.edit().putBoolean(KEY_IS_TRACKING, false).apply()
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        acquireWakeLock()
        isRunning = true

        if (!locationUpdatesActive) {
            isStationaryMode = false
            consecutiveStationaryCount = 0
            startLocationUpdates(stationary = false)
        }

        // Flush any buffered offline points when config/network resumes
        networkExecutor.execute { flushOfflineQueue() }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopLocationUpdates()
        releaseWakeLock()
        isRunning = false
        networkExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Live Location Tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent notification while sharing live driver location with FleetOS"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun startForegroundNotification() {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = if (launchIntent != null) {
            PendingIntent.getActivity(this, 0, launchIntent, pendingFlags)
        } else {
            null
        }

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NVAN Navigator — Live Tracking Active")
            .setContentText("Sharing live GPS location with dispatch")
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .apply {
                if (pendingIntent != null) setContentIntent(pendingIntent)
            }
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:NvanLocationWakeLock").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L) // 4-hour safety cap, re-acquired on start/config
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire WakeLock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            wakeLock = null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release WakeLock", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates(stationary: Boolean) {
        try {
            fusedLocationClient.removeLocationUpdates(locationCallback)
            val request = if (stationary) {
                LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, STATIONARY_INTERVAL_MS)
                    .setMinUpdateIntervalMillis(STATIONARY_MIN_INTERVAL_MS)
                    .setWaitForAccurateLocation(false)
                    .build()
            } else {
                LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, MOVING_INTERVAL_MS)
                    .setMinUpdateIntervalMillis(MOVING_MIN_INTERVAL_MS)
                    .setMinUpdateDistanceMeters(MOVING_MIN_DISTANCE_M)
                    .setWaitForAccurateLocation(false)
                    .build()
            }

            fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
            locationUpdatesActive = true
            isStationaryMode = stationary
            Log.d(TAG, "Started location updates (stationary=$stationary)")
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing location permission for updates", e)
            locationUpdatesActive = false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start location updates", e)
            locationUpdatesActive = false
        }
    }

    private fun stopLocationUpdates() {
        try {
            fusedLocationClient.removeLocationUpdates(locationCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Error removing location updates", e)
        }
        locationUpdatesActive = false
    }

    private fun adjustPollingRate(location: Location) {
        val speed = if (location.hasSpeed()) location.speed else 0f
        if (speed < STATIONARY_SPEED_THRESHOLD_MPS) {
            consecutiveStationaryCount++
            if (!isStationaryMode && consecutiveStationaryCount >= STATIONARY_FIXES_THRESHOLD) {
                startLocationUpdates(stationary = true)
            }
        } else {
            consecutiveStationaryCount = 0
            if (isStationaryMode) {
                startLocationUpdates(stationary = false)
            }
        }
    }

    private fun enqueueAndUpload(location: Location) {
        val fixJson = JSONObject().apply {
            put("latitude", location.latitude)
            put("longitude", location.longitude)
            put("altitude", if (location.hasAltitude()) location.altitude else 0.0)
            put("accuracy", if (location.hasAccuracy()) location.accuracy.toDouble() else 0.0)
            put("speed", if (location.hasSpeed()) location.speed.toDouble() else 0.0)
            put("heading", if (location.hasBearing()) location.bearing.toDouble() else 0.0)
            put("timestamp", formatIsoTimestamp(location.time))
        }

        synchronized(queueLock) {
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existingRaw = prefs.getString(KEY_OFFLINE_QUEUE, "[]") ?: "[]"
            val arr = try {
                JSONArray(existingRaw)
            } catch (_: Exception) {
                JSONArray()
            }
            arr.put(fixJson)
            val trimmed = if (arr.length() > MAX_QUEUE_SIZE) {
                val next = JSONArray()
                for (i in (arr.length() - MAX_QUEUE_SIZE) until arr.length()) {
                    next.put(arr.get(i))
                }
                next
            } else {
                arr
            }
            prefs.edit().putString(KEY_OFFLINE_QUEUE, trimmed.toString()).apply()
        }

        networkExecutor.execute { flushOfflineQueue() }
    }

    private fun flushOfflineQueue() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val host = prefs.getString(KEY_HOST, "")?.trim()?.trimEnd('/') ?: ""
        val namespace = prefs.getString(KEY_NAMESPACE, "v1")?.trim()?.trim('/') ?: "v1"
        val driverId = prefs.getString(KEY_DRIVER_ID, "")?.trim() ?: ""
        val deviceUid = prefs.getString(KEY_DEVICE_UID, "")?.trim() ?: ""
        val token = prefs.getString(KEY_TOKEN, "")?.trim() ?: ""

        if (host.isEmpty() || driverId.isEmpty() || token.isEmpty()) {
            return
        }

        val queueSnapshot: JSONArray = synchronized(queueLock) {
            val raw = prefs.getString(KEY_OFFLINE_QUEUE, "[]") ?: "[]"
            try {
                JSONArray(raw)
            } catch (_: Exception) {
                JSONArray()
            }
        }

        if (queueSnapshot.length() == 0) return

        var uploadedCount = 0
        for (i in 0 until queueSnapshot.length()) {
            val fix = queueSnapshot.optJSONObject(i) ?: continue
            val driverOk = postJson(
                urlStr = "$host/$namespace/drivers/$driverId/track",
                token = token,
                body = fix
            )
            if (!driverOk) {
                break
            }
            if (deviceUid.isNotEmpty()) {
                val deviceBody = JSONObject().apply {
                    put("device_uid", deviceUid)
                    put("driver_id", driverId)
                    put("latitude", fix.optDouble("latitude"))
                    put("longitude", fix.optDouble("longitude"))
                    put("speed", fix.optDouble("speed", 0.0))
                    put("heading", fix.optDouble("heading", 0.0))
                    put("is_online", true)
                }
                postJson(
                    urlStr = "$host/v1/nvan/driver/device-track",
                    token = token,
                    body = deviceBody
                )
            }
            uploadedCount++
        }

        if (uploadedCount > 0) {
            synchronized(queueLock) {
                val latestRaw = prefs.getString(KEY_OFFLINE_QUEUE, "[]") ?: "[]"
                val latestArr = try {
                    JSONArray(latestRaw)
                } catch (_: Exception) {
                    JSONArray()
                }
                val remaining = JSONArray()
                for (i in uploadedCount until latestArr.length()) {
                    remaining.put(latestArr.get(i))
                }
                prefs.edit().putString(KEY_OFFLINE_QUEUE, remaining.toString()).apply()
            }
        }
    }

    private fun postJson(urlStr: String, token: String, body: JSONObject): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 10_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "@fleetbase/navigator-app")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body.toString())
                writer.flush()
            }
            val code = conn.responseCode
            code in 200..299
        } catch (e: Exception) {
            Log.w(TAG, "HTTP POST failed for $urlStr: ${e.message}")
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun formatIsoTimestamp(timeMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(timeMs))
    }
}
