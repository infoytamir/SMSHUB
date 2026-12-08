package com.telepulse.portal

import android.content.Intent
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads a new APK into `cacheDir/updates` and hands it to
 * [ApkInstaller]. Mirrors the original self-updater: only `https` URLs whose
 * host matches the portal host are accepted, progress is throttled to whole
 * percent steps, and the file is written to `<name>.apk.tmp` then renamed.
 */
object UpdateManager {

    private val UNRESOLVED = Regex("[^A-Za-z0-9._-]")

    fun start(
        activity: MainActivity,
        downloadUrl: String,
        bearerToken: String,
        versionName: String
    ): Boolean {
        // On Android 8.0+ the install-unknown-apps permission must be granted
        // before anything else happens (mirrors the original order).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            activity.postUpdateProgress(
                "permission_required",
                "Enable 'Allow from this source' then tap Update Now again.",
                0
            )
            activity.runOnUiThread { openUnknownSourcesSettings(activity) }
            return false
        }

        // Claim the single update slot. If one is already in flight the original
        // returns true (the request is a no-op, not an error).
        if (!activity.beginUpdate()) return true

        // Resolve relative URLs against the portal base, then validate origin.
        val resolved = resolveUrl(activity, downloadUrl)
        val uri = Uri.parse(resolved)
        val scheme = uri.scheme?.lowercase() ?: ""
        val host = uri.host?.lowercase() ?: ""
        val sameHost = host.isNotEmpty() && host == activity.portalHost
        if (scheme != "https" || !sameHost) {
            activity.endUpdate()
            activity.postUpdateProgress("error", "Blocked untrusted update origin.", 0)
            return false
        }

        val name = UNRESOLVED.replace(versionName, "_").ifEmpty { "latest" }
        val dir = File(activity.cacheDir, PortalConfig.UPDATE_DIR)
        // The directory itself is created on the worker thread, after the HTTP
        // 200 check (mirrors the original).
        val apkFile = File(dir, "smshub-$name.apk")
        val tmpFile = File(dir, "smshub-$name.apk.tmp")

        Thread {
            download(activity, resolved, bearerToken, dir, apkFile, tmpFile)
        }.start()
        return true
    }

    private fun openUnknownSourcesSettings(activity: MainActivity) {
        try {
            activity.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    .setData(Uri.parse("package:${activity.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Throwable) {
        }
    }

    private fun resolveUrl(activity: MainActivity, downloadUrl: String): String {
        if (downloadUrl.startsWith("https://")) return downloadUrl
        val path = if (downloadUrl.startsWith("/")) downloadUrl else "/$downloadUrl"
        return activity.portalUrl + path
    }

    private fun download(
        activity: MainActivity,
        resolvedUrl: String,
        bearerToken: String,
        dir: File,
        apkFile: File,
        tmpFile: File
    ) {
        activity.postUpdateProgress("downloading", "Connecting...", 0)

        var connection: HttpURLConnection? = null
        var finished = false
        try {
            val conn = (URL(resolvedUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 45_000
                setRequestProperty("X-TelePulse-App", PortalConfig.APP_TAG)
                setRequestProperty("X-App-Version-Code", PortalConfig.VERSION_CODE.toString())
                setRequestProperty("X-App-Version-Name", PortalConfig.VERSION_NAME)
                if (bearerToken.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
            }
            connection = conn

            val code = conn.responseCode
            if (code != 200) {
                activity.postUpdateProgress("error", "Download failed (HTTP $code)", 0)
                return
            }

            // Directory + stream are set up only once the server said OK.
            if (!dir.exists()) dir.mkdirs()

            val total = conn.contentLengthLong
            val input = conn.inputStream
            FileOutputStream(tmpFile).use { output ->
                val buffer = ByteArray(16_384)
                var written = 0L
                var lastPercent = -1
                while (true) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    output.write(buffer, 0, n)
                    written += n
                    if (total > 0) {
                        // Original clamps to 1..99 so long files never look stuck.
                        val percent = ((written * 100) / total).toInt().coerceIn(1, 99)
                        if (percent != lastPercent) {
                            activity.postUpdateProgress("downloading", "Downloading $percent%...", percent)
                            lastPercent = percent
                        }
                    }
                }
                input.close()
            }

            if (apkFile.exists()) apkFile.delete()
            tmpFile.renameTo(apkFile)

            finished = true
            activity.postUpdateProgress("ready", "Download complete", 100)
            activity.launchInstaller(apkFile)
        } catch (t: Throwable) {
            val message = t.message ?: "network error"
            activity.postUpdateProgress("error", "Update failed: $message", 0)
        } finally {
            connection?.disconnect()
            if (finished) {
                // Re-emitted last so the sentinel is what the web app sees after
                // any "installing" message from the installer launch.
                activity.postUpdateProgress("ready", "Download complete", 100)
            }
            activity.endUpdate()
        }
    }
}
