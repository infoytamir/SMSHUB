package com.telepulse.portal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared, dependency-free helpers for the native screens. */
object Ui {

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    /** Copies [text] to the clipboard and shows a short confirmation. */
    fun copy(context: Context, text: String, label: String = "Copied") {
        if (text.isBlank()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(context, "$label: $text")
    }

    /** Opens an http(s) or tg:// URL in whichever app can handle it. */
    fun openUrl(context: Context, url: String) {
        if (url.isBlank()) return
        try {
            val intent = if (url.startsWith("tg:") || url.startsWith("http")) {
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse("https://$url"))
            }
            context.startActivity(intent)
        } catch (t: Throwable) {
            toast(context, "No app can open this link")
        }
    }

    /** "$" + fixed decimals, using the configured symbol when present. */
    fun money(symbol: String, value: Double, decimals: Int = 4): String {
        val sym = symbol.ifBlank { "$" }
        return sym + String.format(Locale.US, "%.${decimals}f", value)
    }

    /** 1733500000.0 -> "10h", "3m", "2d" (compact, for list rows). */
    fun ageShort(epochSeconds: Double): String {
        if (epochSeconds <= 0.0) return "—"
        val now = System.currentTimeMillis() / 1000.0
        val diff = (now - epochSeconds).coerceAtLeast(0.0).toLong()
        return when {
            diff < 60 -> "${diff}s"
            diff < 3600 -> "${diff / 60}m"
            diff < 86_400 -> "${diff / 3600}h"
            else -> "${diff / 86_400}d"
        }
    }

    /** 1733500000.0 -> "08 Dec" (for payment rows). */
    fun dateShort(epochSeconds: Double): String {
        if (epochSeconds <= 0.0) return "—"
        return SimpleDateFormat("dd MMM", Locale.US).format(Date((epochSeconds * 1000).toLong()))
    }

    /** 200 -> "0.02" (muted rate format used across the app). */
    fun rate(value: Double): String = "+$" + String.format(Locale.US, "%.4f", value)

    fun inflate(context: Context, layout: Int, parent: ViewGroup?): View =
        android.view.LayoutInflater.from(context).inflate(layout, parent, false)

    /**
     * Parses a color literal like "#E8794A" safely; returns [fallback] when the
     * string is missing or malformed.
     */
    fun color(value: String?, fallback: Int): Int {
        if (value.isNullOrBlank()) return fallback
        return try {
            Color.parseColor(value)
        } catch (t: Throwable) {
            fallback
        }
    }

    /**
     * Builds a small rounded "code chip" TextView used for OTP codes, tinted
     * for the live/expired state.
     */
    fun codeChip(context: Context, code: String, live: Boolean): TextView {
        val tv = TextView(context)
        tv.text = code
        tv.textSize = 15f
        tv.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6))
        tv.letterSpacing = 0.15f
        tv.typeface = android.graphics.Typeface.DEFAULT_BOLD
        if (live) {
            tv.setTextColor(Color.parseColor("#4CC38A"))
            tv.background = ContextCompat.getDrawable(context, R.drawable.bg_chip_code)
        } else {
            tv.setTextColor(Color.parseColor("#A6988D"))
            tv.background = ContextCompat.getDrawable(context, R.drawable.bg_pill)
        }
        return tv
    }

    /** Convenience: `obj.optString` with a trimmed fallback. */
    fun text(o: JSONObject?, key: String, fallback: String = ""): String =
        o?.optString(key, fallback) ?: fallback

    /**
     * Short badge label for a service name: known brands map to a 2–3 letter
     * tag ("WhatsApp" → "WA"), otherwise the first letters of the words/name.
     */
    fun short(name: String): String {
        val raw = name.trim()
        if (raw.isEmpty()) return "?"
        val lower = raw.lowercase()
        val table = listOf(
            "whatsapp" to "WA", "telegram" to "TG", "instagram" to "IG",
            "facebook" to "FB", "google" to "GG", "twitter" to "X",
            "tiktok" to "TT", "discord" to "DC", "amazon" to "AMZ",
            "uber" to "UBR", "binance" to "BNB", "signal" to "SG",
            "gemini" to "GEM", "tinder" to "TND", "paypal" to "PP",
            "netflix" to "NFX", "linkedin" to "LI", "yahoo" to "YH"
        )
        for ((key, short) in table) if (key in lower) return short
        val cleaned = raw.filter { it.isLetterOrDigit() }
        return if (cleaned.isEmpty()) "?" else cleaned.take(2).uppercase()
    }

    /** Returns a brand color for a service name, or [fallback] if unknown. */
    fun colorString(name: String, fallback: String): String {
        val lower = name.trim().lowercase()
        return when {
            "melbet" in lower -> "#F2743F"
            "facebook" in lower -> "#3b5998"
            "paypal" in lower -> "#0070ba"
            "tiktok" in lower -> "#FE2C55"
            "shein" in lower -> "#FF0055"
            "imo" in lower -> "#3EB0FF"
            "tinder" in lower -> "#FF4035"
            "rednote" in lower -> "#FF0000"
            "uber" in lower -> "#000000"
            "whatsapp" in lower -> "#25D366"
            "dls" in lower -> "#FF0000"
            "ebay" in lower -> "#244f8c"
            else -> fallback
        }
    }
}
