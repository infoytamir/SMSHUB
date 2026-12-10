package com.amir.otphub

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Thin JSON client for the bot's mini-app API (`miniapp/public/api.php`).
 *
 * Two authentication paths exist there:
 *
 *  - Telegram Mini App: `initData` signed with the bot token (not possible
 *    inside a plain Android app).
 *  - **This app:** an app key. The user sends `/key` in Telegram, the bot
 *    replies with a 12-character key, and [signInWithKey] exchanges it for a
 *    long-lived bearer token stored by [BotSession].
 *
 * Every call is asynchronous: results are delivered on the main thread.
 */
object BotApi {

    /** Base URL of the PHP endpoint (no trailing slash, no `/api.php`). */
    private val apiUrl: String = PortalConfig.PORTAL_URL.trimEnd('/') + PortalConfig.API_PATH

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bot-api").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    /** Callback for a single API round-trip. */
    fun interface Callback {
        /** [data] is the parsed body on success, null when [error] is set. */
        fun onResult(data: JSONObject?, error: String?)
    }

    // -----------------------------------------------------------------------
    // Sign in
    // -----------------------------------------------------------------------

    /**
     * Exchanges a 12-character app key (from `/key` in the bot) for a session.
     *
     * On success the bearer token is persisted in [BotSession] and the callback
     * receives `status = "ready"` plus the `bot` username (for the "Get key"
     * shortcut). A wrong key comes back with `ok = false` and an `error`.
     */
    fun signInWithKey(key: String, cb: Callback) {
        post(
            JSONObject().put("action", "auth_key").put("key", key),
            null
        ) { data, error ->
            if (data != null && data.optBoolean("ok", false) && data.optString("status") == "ready") {
                val token = data.optString("token", "")
                if (token.length == 40) BotSession.setToken(token)
            }
            cb.onResult(data, error)
        }
    }

    /**
     * Public (unauthenticated) lookup of the bot username, so the login screen
     * can offer an "Open bot" button before the user is signed in.
     */
    fun botInfo(cb: Callback) {
        post(JSONObject().put("action", "auth_bot"), null, cb)
    }

    // -----------------------------------------------------------------------
    // Data actions (require a stored session token)
    // -----------------------------------------------------------------------

    /** `me` — profile, balance and app config for the signed-in user. */
    fun me(cb: Callback) = call("me", JSONObject(), cb)

    /** `state` — numbers, events, live feed and catalog version. */
    fun state(catV: Int, page: Int, cb: Callback) = call(
        "state",
        JSONObject().put("cat_v", catV).put("page", page),
        cb
    )

    /** `catalog` — available services. */
    fun catalog(cb: Callback) = call("catalog", JSONObject(), cb)

    /** `live` — one page of the global Live OTP feed. */
    fun live(page: Int, cb: Callback) = call("live", JSONObject().put("page", page), cb)

    /** `assign` — takes [qty] numbers for a service/country (optional prefix filter). */
    fun assign(service: String, country: String, prefix: String, qty: Int, cb: Callback) = call(
        "assign",
        JSONObject().put("service", service).put("country", country)
            .put("qty", qty.coerceIn(1, 50))
            .apply {
                if (prefix.isNotBlank()) put("prefix", prefix)
            },
        cb
    )

    /** `release` — returns one active number (or all) to stock. */
    fun release(number: String, cb: Callback) = call(
        "release",
        if (number.isBlank()) JSONObject() else JSONObject().put("number", number),
        cb
    )

    /** `change` — swaps the current number(s) for fresh ones (same service). */
    fun change(prefix: String, cb: Callback) = call(
        "change",
        if (prefix.isBlank()) JSONObject() else JSONObject().put("prefix", prefix),
        cb
    )

    /** `use_prefix` — assigns a number matching a live-feed row's prefix. */
    fun usePrefix(service: String, countryCode: String, prefix: String, cb: Callback) = call(
        "use_prefix",
        JSONObject().put("service", service).put("country", countryCode).put("prefix", prefix),
        cb
    )

    /** `withdrawals` — withdrawal history. */
    fun withdrawals(cb: Callback) = call("withdrawals", JSONObject(), cb)

    /** `notifications` — recent account notifications (clears the store server-side). */
    fun notifications(cb: Callback) = call("notifications", JSONObject(), cb)

    /** `refer` — the user's personal referral link. */
    fun refer(cb: Callback) = call("refer", JSONObject(), cb)

    /** `leaderboard` — one page of the OTP leaderboard for [mode]. */
    fun leaderboard(mode: String, cb: Callback) = call(
        "leaderboard", JSONObject().put("mode", mode), cb
    )

    /** `prefix` — stores the user's preferred number prefix. */
    fun setPrefix(prefix: String, cb: Callback) = call(
        "prefix", JSONObject().put("prefix", prefix), cb
    )

    /** Generic action call; [action] must be one api.php accepts. */
    fun call(action: String, payload: JSONObject, cb: Callback) {
        val token = BotSession.token()
        if (token.isEmpty()) {
            cb.onResult(null, "Not signed in")
            return
        }
        post(payload.put("action", action).put("token", token), token, cb)
    }

    // -----------------------------------------------------------------------
    // Transport
    // -----------------------------------------------------------------------

    /**
     * POSTs [payload] to `api.php`. [token] is only used to decide whether the
     * request should skip the "signed in" guard, the payload already carries it.
     */
    private fun post(payload: JSONObject, token: String?, cb: Callback) {
        worker.execute {
            var result: JSONObject? = null
            var error: String? = null
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                    // Identifies the native client to the PHP endpoint / logs.
                    setRequestProperty("X-TelePulse-App", PortalConfig.APP_TAG)
                    setRequestProperty("X-App-Version-Code", PortalConfig.VERSION_CODE.toString())
                    setRequestProperty("X-App-Version-Name", PortalConfig.VERSION_NAME)
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(payload.toString())
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.let { input ->
                    BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                        val out = StringBuilder()
                        val buf = CharArray(4096)
                        while (true) {
                            val n = reader.read(buf)
                            if (n < 0) break
                            out.append(buf, 0, n)
                        }
                        out.toString()
                    }
                }.orEmpty()

                if (text.isBlank()) {
                    error = "Empty response (HTTP $code)"
                } else {
                    result = try {
                        JSONObject(text)
                    } catch (e: Exception) {
                        // The server answered with HTML (a 404/500 page, a proxy
                        // error page, ...) instead of JSON. Never surface the raw
                        // body — the user would only see "<!DOCTYPE ...".
                        error = when {
                            code == 404 -> "Web endpoint not found (HTTP 404) — check the deploy"
                            code >= 500 -> "Server error (HTTP $code)"
                            else -> "Bad server response (HTTP $code)"
                        }
                        null
                    }
                }

                if (result != null && !result.optBoolean("ok", false)) {
                    error = result.optString("error", "Request failed (HTTP $code)")
                    // A dead session should send the user back to the login screen.
                    if (code == 401 || error == "Session expired") {
                        BotSession.clear()
                    }
                }
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            }
            // Keep the socket in the HTTP keep-alive pool instead of calling
            // disconnect(), so the next action reuses the connection and skips
            // a fresh TCP/TLS handshake.

            val body = result
            val message = error
            main.post { cb.onResult(body, message) }
        }
    }
}
