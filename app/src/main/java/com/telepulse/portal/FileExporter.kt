package com.telepulse.portal

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.Base64
import java.io.File
import java.io.FileOutputStream

/**
 * Writes exported files (CSV OTP history, update APKs) into the public
 * Downloads collection, falling back to the app-specific folder on API < 29.
 * The native screens call this directly, with no WebView involved.
 */
object FileExporter {

    private val UNSAFE = Regex("[^A-Za-z0-9._-]")

    /** Decodes [base64Data] and saves it under [filename] in Downloads. */
    fun saveBase64File(context: Context, filename: String, mimeType: String, base64Data: String): Boolean {
        var name = UNSAFE.replace(filename, "_")
        if (name.isEmpty()) name = "smshub-export.xlsx"

        val bytes = try {
            Base64.decode(base64Data, Base64.DEFAULT)
        } catch (t: Throwable) {
            return false
        }
        if (bytes.isEmpty()) return false

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaContentResolver(context, name, mimeType, bytes)
        } else {
            saveToExternalDownloads(context, name, bytes)
        }
    }

    private fun saveViaContentResolver(
        context: Context,
        name: String,
        mimeType: String,
        bytes: ByteArray
    ): Boolean {
        return try {
            val values = ContentValues().apply {
                put("_display_name", name)
                put("mime_type", if (mimeType.isNotBlank()) mimeType else "application/octet-stream")
                put("relative_path", Environment.DIRECTORY_DOWNLOADS)
                put("is_pending", 1)
            }
            val resolver = context.contentResolver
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

    @Suppress("DEPRECATION")
    private fun saveToExternalDownloads(context: Context, name: String, bytes: ByteArray): Boolean = try {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        FileOutputStream(File(dir, name)).use { it.write(bytes) }
        true
    } catch (t: Throwable) {
        false
    }
}
