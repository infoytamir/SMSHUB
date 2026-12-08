package com.telepulse.portal

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Launches the system package installer for a downloaded APK via a
 * [FileProvider] content URI (required since Android 7.0).
 *
 * The install-unknown-apps permission check happens up-front in
 * [UpdateManager.start] (as in the original), so it is not repeated here.
 */
object ApkInstaller {

    fun install(context: Context, apkFile: File) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                PortalConfig.FILE_PROVIDER_AUTHORITY,
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            (context as? MainActivity)?.postUpdateProgress("installing", "Opening installer...", 100)
        } catch (t: Throwable) {
            val message = t.message ?: "unknown"
            (context as? MainActivity)
                ?.postUpdateProgress("error", "Could not launch installer: $message", 0)
        }
    }
}
