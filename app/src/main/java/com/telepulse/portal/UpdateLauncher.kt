package com.telepulse.portal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app APK updater.
 *
 * The update manifest is read from the bot bridge's `state` reply is not part
 * of the contract, so the download URL is supplied by the caller (the settings
 * screen) and verified here: only `https` URLs on the portal host are accepted.
 */
object UpdateLauncher {

    private val UNSAFE = Regex("[^A-Za-z0-9._-]")

    /**
     * Downloads [downloadUrl] and launches the system package installer.
     *
     * @return false when the install-unknown-apps permission still has to be
     *         granted (the settings screen is opened in that case).
     */
    fun start(activity: Activity, downloadUrl: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            Ui.toast(activity, "Allow installs from this source, then tap again")
            openUnknownSourcesSettings(activity)
            return false
        }

        val uri = Uri.parse(downloadUrl)
        val scheme = uri.scheme?.lowercase() ?: ""
        val host = uri.host?.lowercase() ?: ""
        val portalHost = (Uri.parse(PortalConfig.PORTAL_URL).host ?: "").lowercase()
        if (scheme != "https" || host.isEmpty() || host != portalHost) {
            Ui.toast(activity, "Blocked untrusted update origin")
            return false
        }

        Thread { download(activity, downloadUrl) }.start()
        return true
    }

    private fun openUnknownSourcesSettings(activity: Activity) {
        try {
            activity.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    .setData(Uri.parse("package:${activity.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Throwable) {
        }
    }

    private fun download(activity: Activity, url: String) {
        var conn: HttpURLConnection? = null
        try {
            val dir = File(activity.cacheDir, PortalConfig.UPDATE_DIR)
            if (!dir.exists()) dir.mkdirs()
            val name = UNSAFE.replace(PortalConfig.VERSION_NAME, "_").ifEmpty { "latest" }
            val apk = File(dir, "smshub-$name.apk")
            val tmp = File(dir, "smshub-$name.apk.tmp")

            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 45_000
                setRequestProperty("X-TelePulse-App", PortalConfig.APP_TAG)
            }
            if (conn.responseCode != 200) {
                report(activity, "Download failed (HTTP ${conn.responseCode})")
                return
            }
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(16_384)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            if (apk.exists()) apk.delete()
            tmp.renameTo(apk)
            install(activity, apk)
        } catch (t: Throwable) {
            report(activity, "Update failed: ${t.message ?: "network error"}")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun install(activity: Activity, apk: File) {
        try {
            val uri = FileProvider.getUriForFile(activity, PortalConfig.FILE_PROVIDER_AUTHORITY, apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (t: Throwable) {
            report(activity, "Could not open installer: ${t.message ?: "unknown"}")
        }
    }

    private fun report(activity: Activity, message: String) {
        activity.runOnUiThread { Ui.toast(activity, message) }
    }
}
