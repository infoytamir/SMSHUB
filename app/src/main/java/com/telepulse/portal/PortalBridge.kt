package com.telepulse.portal

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The object exposed to the web app as `window.TelePulseNative`.
 *
 * Every method here is callable from JavaScript, so it stays deliberately
 * narrow: clipboard, branding/version, battery-optimisation prompt, base64 file
 * export, theme + session control, OTP notifications, vibration and the APK
 * self-updater.
 */
class PortalBridge(private val activity: MainActivity) {

    // ---------------------------------------------------------------------
    // Clipboard
    // ---------------------------------------------------------------------

    /** Copies [text] to the system clipboard (labelled "SMSHUB"). */
    @JavascriptInterface
    fun copyText(text: String) {
        activity.runOnUiThread {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SMSHUB", text))
        }
    }

    /**
     * Returns the current clipboard text, or "" when unavailable.
     *
     * Mirrors the original: the read is marshalled onto the main looper (the
     * clipboard is only reliably readable from the focused app on Android 10+)
     * and awaited for at most 1500 ms.
     */
    @JavascriptInterface
    fun readClipboard(): String {
        if (activity.isFinishing || activity.isDestroyed) return ""

        val result = AtomicReference("")
        val latch = CountDownLatch(1)
        val handler = Handler(Looper.getMainLooper())
        val task = Runnable {
            var value = ""
            try {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    val cm =
                        activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = cm?.primaryClip
                    if (clip != null && clip.itemCount > 0) {
                        value = clip.getItemAt(0).coerceToText(activity)?.toString() ?: ""
                    }
                }
            } catch (t: Throwable) {
                value = ""
            }
            result.set(value)
            latch.countDown()
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run()
        } else {
            if (!handler.post(task)) return ""
            try {
                latch.await(1500, TimeUnit.MILLISECONDS)
            } catch (t: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return result.get() ?: ""
    }

    // ---------------------------------------------------------------------
    // Branding / version
    // ---------------------------------------------------------------------

    @JavascriptInterface
    fun getBotId(): String = activity.botIdValue()

    @JavascriptInterface
    fun getBotName(): String = activity.botNameValue()

    /** Static handshake tag identifying the native shell to the backend. */
    @JavascriptInterface
    fun getHandshakeToken(): String = PortalConfig.APP_TAG

    @JavascriptInterface
    fun getVersionCode(): Int = PortalConfig.VERSION_CODE

    @JavascriptInterface
    fun getVersionName(): String = PortalConfig.VERSION_NAME

    // ---------------------------------------------------------------------
    // Bot API passthrough
    //
    // The mini-app frontend normally talks to api.php itself, but inside a
    // WebView its fetch() cannot attach the pairing token. These two methods
    // let the page ask the native layer to perform the call instead.
    // ---------------------------------------------------------------------

    /** True once a pairing token is stored. */
    @JavascriptInterface
    fun isSignedIn(): Boolean = BotSession.isSignedIn()

    /** Signs out of the bot (clears the stored pairing token). */
    @JavascriptInterface
    fun signOut() = BotSession.clear()

    /**
     * Performs one api.php action and reports the raw JSON body back to the
     * page through `window.__onApiResult(requestId, json)`.
     *
     * Asynchronous on purpose: a synchronous `@JavascriptInterface` call would
     * block the WebView's JS thread for the whole request (up to 30 s), freezing
     * the UI. The page generates `requestId`, passes it here, and resolves its
     * pending promise when the result arrives. The returned JSON is never null.
     */
    @JavascriptInterface
    fun apiCallAsync(requestId: String, action: String, payloadJson: String) {
        fun fail(message: String) {
            activity.dispatchApiResult(
                requestId,
                JSONObject().put("ok", false).put("error", message).toString()
            )
        }
        if (!BotSession.isSignedIn()) {
            fail("Not signed in")
            return
        }
        val payload = try {
            if (payloadJson.isBlank()) JSONObject() else JSONObject(payloadJson)
        } catch (t: Throwable) {
            fail("Bad payload")
            return
        }
        BotApi.call(action, payload) { data, error ->
            val json = if (data != null) {
                data.toString()
            } else {
                JSONObject().put("ok", false).put("error", error ?: "Request failed").toString()
            }
            activity.dispatchApiResult(requestId, json)
        }
    }

    // ---------------------------------------------------------------------
    // Battery optimisation
    // ---------------------------------------------------------------------

    @JavascriptInterface
    fun isIgnoringBatteryOptimizations(): Boolean {
        // No SDK guard in the original: PowerManager.isIgnoringBatteryOptimizations
        // exists from API 23, below our minSdk of 24.
        val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(activity.packageName)
    }

    /** Opens the ignore-battery-optimisations settings screen. Always true. */
    @JavascriptInterface
    fun requestIgnoreBatteryOptimizations(): Boolean {
        activity.runOnUiThread { openBatterySettings() }
        return true
    }

    private fun openBatterySettings() {
        // No SDK guard in the original (both APIs exist from 23).
        val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && pm.isIgnoringBatteryOptimizations(activity.packageName)) {
            android.widget.Toast.makeText(
                activity,
                "Background Keep-Alive is already unrestricted",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        try {
            val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${activity.packageName}"))
            activity.startActivity(intent)
        } catch (t: Throwable) {
            try {
                activity.startActivity(
                    Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                )
            } catch (_: Throwable) {
            }
        }
    }

    // ---------------------------------------------------------------------
    // File export
    // ---------------------------------------------------------------------

    /**
     * Decodes [base64Data] and saves it to the public Downloads collection.
     * Returns true when the bytes were written.
     */
    @JavascriptInterface
    fun saveBase64File(filename: String, mimeType: String, base64Data: String): Boolean {
        var name = Regex("[^A-Za-z0-9._-]").replace(filename, "_")
        if (name.isEmpty()) name = "smshub-export.xlsx"

        val bytes = try {
            Base64.decode(base64Data, Base64.DEFAULT)
        } catch (t: Throwable) {
            return false
        }
        if (bytes.isEmpty()) return false

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaContentResolver(name, mimeType, bytes)
        } else {
            saveToExternalDownloads(name, bytes)
        }
    }

    @Suppress("DEPRECATION")
    private fun saveViaContentResolver(name: String, mimeType: String, bytes: ByteArray): Boolean {
        return try {
            val values = ContentValues().apply {
                put("_display_name", name)
                // Original uses isBlank() for the mime default.
                put("mime_type", if (mimeType.isNotBlank()) mimeType else "application/octet-stream")
                put("relative_path", Environment.DIRECTORY_DOWNLOADS)
                put("is_pending", 1)
            }
            val resolver = activity.contentResolver
            val collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values) ?: return false
            val out = resolver.openOutputStream(uri)
            if (out == null) {
                resolver.delete(uri, null, null)
                return false
            }
            out.use { it.write(bytes) }
            values.clear()
            values.put("is_pending", 0)
            resolver.update(uri, values, null, null)
            true
        } catch (t: Throwable) {
            false
        }
    }

    private fun saveToExternalDownloads(name: String, bytes: ByteArray): Boolean {
        return try {
            val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: activity.filesDir
            val file = File(dir, name)
            FileOutputStream(file).use { it.write(bytes) }
            true
        } catch (t: Throwable) {
            false
        }
    }

    // ---------------------------------------------------------------------
    // Theme + session
    // ---------------------------------------------------------------------

    /**
     * Sets the shell theme. [theme] is "light" or "dark"; anything else is
     * treated as dark.
     */
    @JavascriptInterface
    fun setTheme(theme: String) {
        activity.runOnUiThread { activity.applyTheme(theme, true) }
    }

    /**
     * Marks the portal session as active/inactive. When active the keep-alive
     * foreground service is started (and the POST_NOTIFICATIONS permission is
     * requested on API 33+); when inactive it is stopped.
     */
    @JavascriptInterface
    fun setSessionActive(active: Boolean, botName: String) {
        activity.setSessionActive(active, botName)
    }

    // ---------------------------------------------------------------------
    // OTP notification
    // ---------------------------------------------------------------------

    /** Shows a heads-up OTP notification with a one-tap copy action. */
    @JavascriptInterface
    fun showOtpNotification(serviceName: String, phone: String, otpCode: String) {
        // Original: code = otpCode.trim() (helpers b0+toString), then empty check.
        val code = otpCode.trim()
        if (code.isEmpty()) return

        val app = activity.applicationContext
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        Notifications.ensureChannels(app)
        // The original passes the raw service name/phone through and relies on
        // `isBlank()` checks inside the builder.
        val notification = Notifications.buildOtpNotification(app, serviceName, phone, code)
        val id = code.hashCode() + 32_767 + 500 + 2000
        nm.notify(id, notification)
    }

    // ---------------------------------------------------------------------
    // Vibration
    // ---------------------------------------------------------------------

    /** Vibrates once for [durationMs], clamped to a short 10..250 ms window. */
    @JavascriptInterface
    fun vibrate(durationMs: Int) {
        val ms = durationMs.coerceIn(10, 250).toLong()
        activity.runOnUiThread { doVibrate(ms) }
    }

    private fun doVibrate(ms: Long) {
        try {
            val vibrator = vibratorOrNull() ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(ms)
            }
        } catch (t: Throwable) {
            // Vibration is best-effort.
        }
    }

    /** Returns the default vibrator, or null when the device has none. */
    private fun vibratorOrNull(): Vibrator? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = activity.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                as? VibratorManager
            return vm?.defaultVibrator
        }
        @Suppress("DEPRECATION")
        return activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    // ---------------------------------------------------------------------
    // Self-updater
    // ---------------------------------------------------------------------

    /**
     * Downloads the APK at [downloadUrl] into the cache and launches the system
     * package installer. Progress is reported to the web app via
     * `window.__onAppUpdateProgress(percent, status, message)`.
     *
     * @param downloadUrl absolute https URL, or a path resolved against the
     *                    portal base URL
     * @param bearerToken optional "Authorization: Bearer ..." token ("" = none)
     * @param versionName human version label; used to name the downloaded file
     * @return true when a download was started (or one is already in flight),
     *         false only when the update was blocked (missing permission or an
     *         untrusted origin). The original returns this `Boolean` to JS.
     */
    @JavascriptInterface
    fun downloadAndInstallUpdate(
        downloadUrl: String,
        bearerToken: String,
        versionName: String
    ): Boolean = UpdateManager.start(activity, downloadUrl, bearerToken, versionName)
}
