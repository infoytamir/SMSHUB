package com.amir.otphub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Typeface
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
    private val letterCache = HashMap<String, Bitmap>()

    /**
     * Cache-busting stamp shared by every avatar URL in this process. The value
     * changes every 10 minutes, matching the server-side avatar cache TTL, so a
     * newly changed profile photo shows up without reinstalling the app.
     */
    fun cacheStamp(): Long = System.currentTimeMillis() / 600_000L

    /**
     * Loads [url] into [view] cropped to a circle. While the request runs — and
     * whenever it fails, or [url] is blank — a coloured letter avatar built from
     * [letter] (the user's name/handle) is shown; when [letter] is blank it falls
     * back to the [fallback] drawable instead.
     */
    fun loadCircle(
        url: String?,
        view: ImageView,
        fallback: Int,
        fallbackUrl: String? = null,
        letter: String? = null,
    ) {
        val src = url?.trim().orEmpty()
        if (src.isEmpty()) {
            view.tag = null
            paintLetter(view, letter, fallback)
            return
        }
        // Tag guards against recycled views receiving a stale bitmap.
        view.tag = src
        cache.get(src)?.let {
            view.setImageBitmap(it)
            return
        }
        paintLetter(view, letter, fallback)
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

    private fun paintLetter(view: ImageView, letter: String?, fallback: Int) {
        // Handles are often "@username"; the visible initial must skip the @.
        val initial = letter.orEmpty()
            .trim()
            .trimStart('@')
            .trimStart()
            .take(1)
            .uppercase()
        if (initial.isNotBlank()) {
            view.setImageBitmap(letterAvatar(initial, letterColor(letter.orEmpty())))
        } else if (fallback != 0) {
            view.setImageResource(fallback)
        } else {
            view.setImageDrawable(null)
        }
    }

    private fun letterColor(seed: String): Int {
        val palette = intArrayOf(
            0xFFE8794A.toInt(), 0xFF5B8DEF.toInt(), 0xFF34A853.toInt(),
            0xFFB06AB3.toInt(), 0xFFF2A03D.toInt(), 0xFF00A3A3.toInt(),
            0xFFD9557A.toInt(), 0xFF7A6FF0.toInt(),
        )
        return palette[Math.floorMod(seed.hashCode(), palette.size)]
    }

    /** Draws a filled circle with the initial in white (cached per letter+colour). */
    private fun letterAvatar(initial: String, color: Int): Bitmap {
        val key = initial + "#" + Integer.toHexString(color)
        letterCache[key]?.let { return it }
        val size = 144
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, circlePaint)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            textSize = size * 0.44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val metrics = textPaint.fontMetrics
        val baseline = size / 2f - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(initial, size / 2f, baseline, textPaint)
        letterCache[key] = bmp
        return bmp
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