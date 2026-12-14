package io.fleetbase.navigator.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.WritableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class NvanLocationModule(private val reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    private val listener: (Location) -> Unit = { location ->
        emitLocationEvent(location)
    }

    override fun getName(): String = "NvanLocationService"

    override fun initialize() {
        super.initialize()
        LocationForegroundService.addLocationListener(listener)
    }

    override fun invalidate() {
        LocationForegroundService.removeLocationListener(listener)
        super.invalidate()
    }

    @ReactMethod
    fun startTracking(config: ReadableMap?, promise: Promise) {
        try {
            val hasFine = ContextCompat.checkSelfPermission(reactContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(reactContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (!hasFine && !hasCoarse) {
                promise.resolve(false)
                return
            }

            val intent = Intent(reactContext, LocationForegroundService::class.java).apply {
                action = LocationForegroundService.ACTION_START
                if (config != null) {
                    if (config.hasKey("host")) putExtra(LocationForegroundService.EXTRA_HOST, config.getString("host"))
                    if (config.hasKey("namespace")) putExtra(LocationForegroundService.EXTRA_NAMESPACE, config.getString("namespace"))
                    if (config.hasKey("driverId")) putExtra(LocationForegroundService.EXTRA_DRIVER_ID, config.getString("driverId"))
                    if (config.hasKey("deviceUid")) putExtra(LocationForegroundService.EXTRA_DEVICE_UID, config.getString("deviceUid"))
                    if (config.hasKey("token")) putExtra(LocationForegroundService.EXTRA_TOKEN, config.getString("token"))
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                reactContext.startForegroundService(intent)
            } else {
                reactContext.startService(intent)
            }
            promise.resolve(true)
        } catch (t: Throwable) {
            promise.reject("START_TRACKING_ERROR", t.message, t)
        }
    }

    @ReactMethod
    fun updateConfig(config: ReadableMap?, promise: Promise) {
        try {
            val intent = Intent(reactContext, LocationForegroundService::class.java).apply {
                action = LocationForegroundService.ACTION_UPDATE_CONFIG
                if (config != null) {
                    if (config.hasKey("host")) putExtra(LocationForegroundService.EXTRA_HOST, config.getString("host"))
                    if (config.hasKey("namespace")) putExtra(LocationForegroundService.EXTRA_NAMESPACE, config.getString("namespace"))
                    if (config.hasKey("driverId")) putExtra(LocationForegroundService.EXTRA_DRIVER_ID, config.getString("driverId"))
                    if (config.hasKey("deviceUid")) putExtra(LocationForegroundService.EXTRA_DEVICE_UID, config.getString("deviceUid"))
                    if (config.hasKey("token")) putExtra(LocationForegroundService.EXTRA_TOKEN, config.getString("token"))
                }
            }
            if (LocationForegroundService.isRunning) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    reactContext.startForegroundService(intent)
                } else {
                    reactContext.startService(intent)
                }
            } else {
                val prefs = reactContext.getSharedPreferences("nvan_location_prefs", Context.MODE_PRIVATE).edit()
                if (config != null) {
                    if (config.hasKey("host")) prefs.putString("host", config.getString("host"))
                    if (config.hasKey("namespace")) prefs.putString("namespace", config.getString("namespace"))
                    if (config.hasKey("driverId")) prefs.putString("driver_id", config.getString("driverId"))
                    if (config.hasKey("deviceUid")) prefs.putString("device_uid", config.getString("deviceUid"))
                    if (config.hasKey("token")) prefs.putString("token", config.getString("token"))
                }
                prefs.apply()
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("UPDATE_CONFIG_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun stopTracking(promise: Promise) {
        try {
            reactContext.getSharedPreferences("nvan_location_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("is_tracking", false)
                .apply()

            if (!LocationForegroundService.isRunning) {
                promise.resolve(true)
                return
            }

            val intent = Intent(reactContext, LocationForegroundService::class.java).apply {
                action = LocationForegroundService.ACTION_STOP
            }
            reactContext.startService(intent)
            promise.resolve(true)
        } catch (t: Throwable) {
            promise.reject("STOP_TRACKING_ERROR", t.message, t)
        }
    }

    @SuppressLint("MissingPermission")
    @ReactMethod
    fun getCurrentPosition(promise: Promise) {
        try {
            val fused = LocationServices.getFusedLocationProviderClient(reactContext)
            val cts = CancellationTokenSource()
            fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                .addOnSuccessListener { location ->
                    if (location != null) {
                        promise.resolve(locationToWritableMap(location))
                    } else {
                        val fallback = LocationForegroundService.lastKnownLocation
                        if (fallback != null) {
                            promise.resolve(locationToWritableMap(fallback))
                        } else {
                            fused.lastLocation
                                .addOnSuccessListener { lastLoc ->
                                    if (lastLoc != null) {
                                        promise.resolve(locationToWritableMap(lastLoc))
                                    } else {
                                        promise.reject("LOCATION_UNAVAILABLE", "Unable to obtain GPS fix")
                                    }
                                }
                                .addOnFailureListener { err ->
                                    promise.reject("LOCATION_ERROR", err.message, err)
                                }
                        }
                    }
                }
                .addOnFailureListener { err ->
                    val fallback = LocationForegroundService.lastKnownLocation
                    if (fallback != null) {
                        promise.resolve(locationToWritableMap(fallback))
                    } else {
                        promise.reject("LOCATION_ERROR", err.message, err)
                    }
                }
        } catch (e: SecurityException) {
            promise.reject("PERMISSION_DENIED", e.message, e)
        } catch (e: Exception) {
            promise.reject("LOCATION_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun isIgnoringBatteryOptimizations(promise: Promise) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val pm = reactContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val ignoring = pm?.isIgnoringBatteryOptimizations(reactContext.packageName) ?: true
                promise.resolve(ignoring)
            } else {
                promise.resolve(true)
            }
        } catch (e: Exception) {
            promise.resolve(false)
        }
    }

    @SuppressLint("BatteryLife")
    @ReactMethod
    fun requestIgnoreBatteryOptimizations(promise: Promise) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${reactContext.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                reactContext.startActivity(intent)
            }
            promise.resolve(true)
        } catch (e: Exception) {
            openPowerManagerSettings(promise)
        }
    }

    @ReactMethod
    fun openPowerManagerSettings(promise: Promise) {
        try {
            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            reactContext.startActivity(intent)
            promise.resolve(true)
        } catch (e: Exception) {
            try {
                val appSettings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${reactContext.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                reactContext.startActivity(appSettings)
                promise.resolve(true)
            } catch (inner: Exception) {
                promise.reject("SETTINGS_ERROR", inner.message, inner)
            }
        }
    }

    @ReactMethod
    fun addListener(eventName: String) {
        // Required for React Native NativeEventEmitter compatibility
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Required for React Native NativeEventEmitter compatibility
    }

    private fun emitLocationEvent(location: Location) {
        if (!reactContext.hasActiveReactInstance()) return
        try {
            reactContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("nvanLocation", locationToWritableMap(location))
        } catch (_: Exception) {
            // Ignore if JS bridge is not ready
        }
    }

    private fun locationToWritableMap(location: Location): WritableMap {
        val coords = Arguments.createMap().apply {
            putDouble("latitude", location.latitude)
            putDouble("longitude", location.longitude)
            putDouble("altitude", if (location.hasAltitude()) location.altitude else 0.0)
            putDouble("accuracy", if (location.hasAccuracy()) location.accuracy.toDouble() else 0.0)
            putDouble("speed", if (location.hasSpeed()) location.speed.toDouble() else 0.0)
            putDouble("heading", if (location.hasBearing()) location.bearing.toDouble() else 0.0)
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")

        return Arguments.createMap().apply {
            putMap("coords", coords)
            putString("timestamp", sdf.format(Date(location.time)))
            putBoolean("is_moving", !location.hasSpeed() || location.speed >= 1.0f)
        }
    }
}
