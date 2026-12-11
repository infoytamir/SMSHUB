package com.amir.otphub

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

    /** Copies a bare code (OTP) and confirms with the digits only. */
    fun copyCode(context: Context, code: String) {
        val clean = code.filter { it.isDigit() }
        if (clean.isBlank()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("OTP", clean))
        toast(context, clean)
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

    /**
     * Clean brand glyph for a service (key/name), or null when we only have a
     * coloured letter badge. Icons are single-path vectors drawn in the brand
     * colour and shown on a white tile.
     */
    fun brandIcon(key: String, name: String): Int? {
        val n = (key + " " + name).lowercase().trim()
        if (n == "x" || n.startsWith("x ") || n.endsWith(" x") || "twitter" in n) {
            return R.drawable.ic_svc2_x
        }
        // Brand icons supplied by the owner (the SVG folder) take priority.
        val v2 = listOf(
            "alipay" to R.drawable.ic_svc2_alipay,
            "bumble" to R.drawable.ic_svc2_bumble,
            "chatgpt" to R.drawable.ic_svc2_chatgpt,
            "openai" to R.drawable.ic_svc2_openai,
            "discord" to R.drawable.ic_svc2_discord,
            "facebook" to R.drawable.ic_svc2_facebook,
            "github" to R.drawable.ic_svc2_github,
            "google" to R.drawable.ic_svc2_google,
            "imo" to R.drawable.ic_svc2_imo,
            "instagram" to R.drawable.ic_svc2_instagram,
            "mastercard" to R.drawable.ic_svc2_mastercard,
            "meta" to R.drawable.ic_svc2_meta,
            "microsoft" to R.drawable.ic_svc2_microsoft,
            "netflix" to R.drawable.ic_svc2_netflix,
            "nvidia" to R.drawable.ic_svc2_nvidia,
            "paypal" to R.drawable.ic_svc2_paypal,
            "samsung" to R.drawable.ic_svc2_samsung,
            "signal" to R.drawable.ic_svc2_signal,
            "slack" to R.drawable.ic_svc2_slack,
            "spotify" to R.drawable.ic_svc2_spotify,
            "stripe" to R.drawable.ic_svc2_stripe,
            "telegram" to R.drawable.ic_svc2_telegram,
            "tiktok" to R.drawable.ic_svc2_tiktok,
            "visa" to R.drawable.ic_svc2_visa,
            "vk" to R.drawable.ic_svc2_vk,
            "wechat" to R.drawable.ic_svc2_wechat,
            "whatsapp" to R.drawable.ic_svc2_whatsapp,
            "yandex" to R.drawable.ic_svc2_yandex,
            "apple" to R.drawable.ic_svc2_apple,
            "binance" to R.drawable.ic_svc2_binance,
        )
        for ((token, res) in v2) if (token in n) return res
        val table = listOf(
            "whatsapp" to R.drawable.ic_svc_whatsapp,
            "telegram" to R.drawable.ic_svc_telegram,
            "facebook" to R.drawable.ic_svc_facebook,
            "instagram" to R.drawable.ic_svc_instagram,
            "linkedin" to R.drawable.ic_svc_linkedin,
            "youtube" to R.drawable.ic_svc_youtube,
            "snapchat" to R.drawable.ic_svc_snapchat,
            "pinterest" to R.drawable.ic_svc_pinterest,
            "discord" to R.drawable.ic_svc_discord,
            "tinder" to R.drawable.ic_svc_tinder,
            "tumblr" to R.drawable.ic_svc_tumblr,
            "soundcloud" to R.drawable.ic_svc_soundcloud,
            "playstation" to R.drawable.ic_svc_playstation,
            "epic" to R.drawable.ic_svc_epicgames,
            "roblox" to R.drawable.ic_svc_roblox,
            "xbox" to R.drawable.ic_svc_xbox,
            "steam" to R.drawable.ic_svc_steam,
            "twitch" to R.drawable.ic_svc_twitch,
            "spotify" to R.drawable.ic_svc_spotify,
            "netflix" to R.drawable.ic_svc_netflix,
            "hulu" to R.drawable.ic_svc_hulu,
            "deezer" to R.drawable.ic_svc_deezer,
            "google" to R.drawable.ic_svc_google,
            "gmail" to R.drawable.ic_svc_gmail,
            "microsoft" to R.drawable.ic_svc_microsoft,
            "apple" to R.drawable.ic_svc_apple,
            "yahoo" to R.drawable.ic_svc_yahoo,
            "proton" to R.drawable.ic_svc_protonmail,
            "slack" to R.drawable.ic_svc_slack,
            "zoom" to R.drawable.ic_svc_zoom,
            "skype" to R.drawable.ic_svc_skype,
            "notion" to R.drawable.ic_svc_notion,
            "openai" to R.drawable.ic_svc_openai,
            "chatgpt" to R.drawable.ic_svc_openai,
            "reddit" to R.drawable.ic_svc_reddit,
            "dropbox" to R.drawable.ic_svc_dropbox,
            "canva" to R.drawable.ic_svc_canva,
            "figma" to R.drawable.ic_svc_figma,
            "paypal" to R.drawable.ic_svc_paypal,
            "binance" to R.drawable.ic_svc_binance,
            "coinbase" to R.drawable.ic_svc_coinbase,
            "ebay" to R.drawable.ic_svc_ebay,
            "amazon" to R.drawable.ic_svc_amazon,
            "aliexpress" to R.drawable.ic_svc_aliexpress,
            "alibaba" to R.drawable.ic_svc_alibabadotcom,
            "shopee" to R.drawable.ic_svc_shopee,
            "foodpanda" to R.drawable.ic_svc_foodpanda,
            "airbnb" to R.drawable.ic_svc_airbnb,
            "grab" to R.drawable.ic_svc_grab,
            "gojek" to R.drawable.ic_svc_gojek,
            "lyft" to R.drawable.ic_svc_lyft,
            "uber" to R.drawable.ic_svc_uber,
            "viber" to R.drawable.ic_svc_viber,
            "wechat" to R.drawable.ic_svc_wechat,
            "line" to R.drawable.ic_svc_line,
            "signal" to R.drawable.ic_svc_signal,
            "rednote" to R.drawable.ic_svc_xiaohongshu,
            "hongshu" to R.drawable.ic_svc_xiaohongshu,
            "vk" to R.drawable.ic_svc_vk,
        )
        for ((token, res) in table) if (token in n) return res
        return null
    }

    /** Seconds -> "mm:ss" (or "h:mm:ss" above an hour). */
    fun clock(totalSec: Long): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    /**
     * URL of the server-side Telegram avatar proxy for [uid]. The proxy keeps
     * the bot token on the server, so it works even when t.me is blocked.
     */
    fun avatarProxy(uid: Long, username: String = ""): String {
        if (uid <= 0) return ""
        val base = PortalConfig.PORTAL_URL.trimEnd('/') + PortalConfig.AVATAR_PATH + "?uid=" + uid
        val u = username.trim().trimStart('@')
        val withName = if (u.isBlank()) base else base + "&username=" + Uri.encode(u)
        // v= refreshes the app-side HTTP/image cache every 10 minutes so a
        // changed Telegram photo appears without a reinstall.
        return withName + "&v=" + Images.cacheStamp()
    }
}
