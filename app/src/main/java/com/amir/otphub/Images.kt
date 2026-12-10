package com.amir.otphub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Tiny dependency-free image loader used for Telegram avatars and the bot logo.
 *
 * Only a handful of images are ever shown (top-bar logo, sidebar avatar), so a
 * small memory cache plus circle cropping is enough — no Glide/Coil needed.
 */
object Images {

    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val pool = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "img-loader").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    /**
     * Loads [url] into [view] cropped to a circle. [fallback] is shown while the
     * request runs and whenever it fails (or [url] is blank).
     */
    fun loadCircle(url: String?, view: ImageView, fallback: Int, fallbackUrl: String? = null) {
        val src = url?.trim().orEmpty()
        if (src.isEmpty()) {
            view.tag = null
            if (fallback != 0) view.setImageResource(fallback) else view.setImageDrawable(null)
            return
        }
        // Tag guards against recycled views receiving a stale bitmap.
        view.tag = src
        cache.get(src)?.let {
            view.setImageBitmap(it)
            return
        }
        if (fallback != 0) view.setImageResource(fallback) else view.setImageDrawable(null)
        pool.execute {
            var bmp = download(src)
            if (bmp == null) {
                val fb = fallbackUrl?.trim().orEmpty()
                if (fb.isNotEmpty()) bmp = download(fb)
            }
            if (bmp == null) return@execute
            val circled = circle(bmp)
            cache.put(src, circled)
            main.post {
                if (view.tag == src) view.setImageBitmap(circled)
            }
        }
    }

    private fun download(url: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (OTP HUB)")
            }
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun circle(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height)
        if (size <= 0) return src
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val left = (src.width - size) / 2
        val top = (src.height - size) / 2
        canvas.drawBitmap(
            src,
            Rect(left, top, left + size, top + size),
            Rect(0, 0, size, size),
            paint
        )
        return output
    }
}