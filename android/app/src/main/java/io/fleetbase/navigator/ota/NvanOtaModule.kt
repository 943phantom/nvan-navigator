package io.fleetbase.navigator.ota

import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import io.fleetbase.navigator.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

class NvanOtaModule(private val reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    companion object {
        private const val TAG = "NvanOtaModule"
        const val PREFS_NAME = "nvan_ota_prefs"
        const val KEY_BUNDLE_PATH = "ota_bundle_path"
        const val KEY_BUNDLE_VERSION = "ota_bundle_version"
        const val KEY_NATIVE_VERSION = "ota_native_version"
        const val KEY_BOOT_ATTEMPTS = "ota_boot_attempts"
        private const val MIN_BUNDLE_BYTES = 50_000L
        private const val MAX_BOOT_ATTEMPTS = 2

        fun resolveActiveBundlePath(context: Context): String? {
            return try {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val path = prefs.getString(KEY_BUNDLE_PATH, null) ?: return null
                val nativeVer = prefs.getString(KEY_NATIVE_VERSION, null)
                if (nativeVer != BuildConfig.VERSION_NAME) {
                    clearOtaBundle(context, path)
                    return null
                }

                val file = File(path)
                if (!file.exists() || file.length() < MIN_BUNDLE_BYTES) {
                    clearOtaBundle(context, path)
                    return null
                }

                val attempts = prefs.getInt(KEY_BOOT_ATTEMPTS, 0) + 1
                if (attempts > MAX_BOOT_ATTEMPTS) {
                    Log.w(TAG, "OTA bundle exceeded max boot attempts; rolling back to embedded bundle")
                    clearOtaBundle(context, path)
                    return null
                }

                prefs.edit().putInt(KEY_BOOT_ATTEMPTS, attempts).apply()
                path
            } catch (e: Exception) {
                Log.w(TAG, "Failed to resolve OTA bundle path", e)
                null
            }
        }

        private fun clearOtaBundle(context: Context, path: String?) {
            try {
                if (!path.isNullOrEmpty()) {
                    File(path).delete()
                }
            } catch (_: Exception) {}
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_BUNDLE_PATH)
                .remove(KEY_BUNDLE_VERSION)
                .remove(KEY_NATIVE_VERSION)
                .putInt(KEY_BOOT_ATTEMPTS, 0)
                .apply()
        }
    }

    private val executor = Executors.newSingleThreadExecutor()

    override fun getName(): String = "NvanOtaService"

    override fun invalidate() {
        executor.shutdownNow()
        super.invalidate()
    }

    @ReactMethod
    fun markBundleHealthy(promise: Promise) {
        try {
            reactContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_BOOT_ATTEMPTS, 0)
                .apply()
            promise.resolve(true)
        } catch (e: Exception) {
            promise.resolve(false)
        }
    }

    @ReactMethod
    fun getOtaStatus(promise: Promise) {
        try {
            val prefs = reactContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val path = prefs.getString(KEY_BUNDLE_PATH, null)
            val bundleVersion = prefs.getInt(KEY_BUNDLE_VERSION, 0)
            val map = Arguments.createMap().apply {
                putString("nativeVersion", BuildConfig.VERSION_NAME)
                putInt("bundleVersion", bundleVersion)
                putBoolean("isOtaActive", !path.isNullOrEmpty() && File(path).exists())
            }
            promise.resolve(map)
        } catch (e: Exception) {
            promise.reject("OTA_STATUS_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun checkAndDownloadUpdate(manifestUrl: String, promise: Promise) {
        executor.execute {
            try {
                val manifestRaw = fetchText(manifestUrl)
                val manifest = JSONObject(manifestRaw)
                val targetNativeVersion = manifest.optString("nativeVersion", "")
                val targetBundleVersion = manifest.optInt("bundleVersion", 0)
                val bundleUrl = manifest.optString("bundleUrl", "")
                val expectedSha256 = manifest.optString("sha256", "").lowercase()

                if (targetNativeVersion != BuildConfig.VERSION_NAME) {
                    promise.resolve(resultMap(updated = false, reason = "native_version_mismatch", bundleVersion = targetBundleVersion))
                    return@execute
                }

                val prefs = reactContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val currentBundleVersion = prefs.getInt(KEY_BUNDLE_VERSION, 0)
                if (targetBundleVersion <= currentBundleVersion || bundleUrl.isEmpty()) {
                    promise.resolve(resultMap(updated = false, reason = "up_to_date", bundleVersion = currentBundleVersion))
                    return@execute
                }

                val otaDir = File(reactContext.filesDir, "nvan_ota").apply { mkdirs() }
                val tmpFile = File(otaDir, "index.android.bundle.tmp")
                val targetFile = File(otaDir, "index.android.bundle")

                val actualSha256 = downloadAndHash(bundleUrl, tmpFile)
                if (tmpFile.length() < MIN_BUNDLE_BYTES) {
                    tmpFile.delete()
                    promise.reject("OTA_INVALID_BUNDLE", "Downloaded bundle too small (${tmpFile.length()} bytes)")
                    return@execute
                }

                if (expectedSha256.isNotEmpty() && actualSha256 != expectedSha256) {
                    tmpFile.delete()
                    promise.reject("OTA_CHECKSUM_MISMATCH", "SHA-256 mismatch: expected $expectedSha256, got $actualSha256")
                    return@execute
                }

                if (targetFile.exists()) {
                    targetFile.delete()
                }
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }

                prefs.edit()
                    .putString(KEY_BUNDLE_PATH, targetFile.absolutePath)
                    .putInt(KEY_BUNDLE_VERSION, targetBundleVersion)
                    .putString(KEY_NATIVE_VERSION, targetNativeVersion)
                    .putInt(KEY_BOOT_ATTEMPTS, 0)
                    .apply()

                promise.resolve(resultMap(updated = true, reason = "downloaded", bundleVersion = targetBundleVersion))
            } catch (e: Exception) {
                Log.w(TAG, "OTA update check failed: ${e.message}")
                promise.reject("OTA_CHECK_FAILED", e.message, e)
            }
        }
    }

    @ReactMethod
    fun consumeLastNativeCrash(promise: Promise) {
        try {
            val prefs = reactContext.getSharedPreferences("nvan_crash_prefs", Context.MODE_PRIVATE)
            val trace = prefs.getString("last_crash", null)
            if (!trace.isNullOrEmpty()) {
                prefs.edit().remove("last_crash").apply()
            }
            promise.resolve(trace)
        } catch (t: Throwable) {
            promise.resolve(null)
        }
    }

    @ReactMethod
    fun reloadApp(promise: Promise) {
        try {
            val launchIntent = reactContext.packageManager.getLaunchIntentForPackage(reactContext.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                reactContext.startActivity(launchIntent)
                promise.resolve(true)
                Process.killProcess(Process.myPid())
            } else {
                promise.resolve(false)
            }
        } catch (e: Exception) {
            promise.reject("RELOAD_ERROR", e.message, e)
        }
    }

    private fun fetchText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code fetching $urlStr")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadAndHash(urlStr: String, dest: File): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            useCaches = false
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code downloading $urlStr")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }

    private fun resultMap(updated: Boolean, reason: String, bundleVersion: Int) =
        Arguments.createMap().apply {
            putBoolean("updated", updated)
            putString("reason", reason)
            putInt("bundleVersion", bundleVersion)
        }
}
