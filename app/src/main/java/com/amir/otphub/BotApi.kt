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

    // A small pool instead of one thread: a slow `state` reply used to block
    // every leaderboard/live request behind it, so the whole app felt 10-20s
    // slow even when only one call was actually slow.
    private val worker = Executors.newFixedThreadPool(4) { r ->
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

    /** In-flight leaderboard requests, keyed by window. */
    private val coalesced = HashMap<String, MutableList<Callback>>()

    /**
     * `leaderboard` — one window of the OTP leaderboard.
     *
     * Taps on the Today/Weekly/All-time tabs while a slow reply is still in
     * flight are merged into that one request; every waiter gets the same
     * answer instead of queueing several more queries behind it.
     */
    fun leaderboard(mode: String, cb: Callback) {
        val token = BotSession.token()
        if (token.isEmpty()) {
            cb.onResult(null, "Not signed in")
            return
        }
        val key = "leaderboard:$mode"
        synchronized(coalesced) {
            val waiters = coalesced[key]
            if (waiters != null) {
                waiters.add(cb)
                return
            }
            coalesced[key] = mutableListOf(cb)
        }
        post(
            JSONObject().put("action", "leaderboard").put("mode", mode).put("token", token),
            token
        ) { data, error ->
            val waiters = synchronized(coalesced) { coalesced.remove(key) }
                ?: return@post
            for (waiter in waiters) waiter.onResult(data, error)
        }
    }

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

    /** Error raised by [callBlocking] carrying the server's `error` message. */
    class ApiException(val apiError: String) : Exception(apiError)

    /**
     * Blocking action call for background workers (the Rida automation
     * service). Uses the stored [BotSession] token and the same endpoint
     * fallback as [post], but returns the parsed body directly instead of
     * hopping to the main thread. Never call this on the main thread.
     */
    fun callBlocking(action: String, payload: JSONObject): JSONObject {
        val token = BotSession.token()
        if (token.isEmpty()) throw ApiException("Not signed in")
        val body = JSONObject(payload.toString())
            .put("action", action)
            .put("token", token)
            .toString()

        val endpoints = ArrayList<String>(2)
        if (PortalConfig.USE_DIRECT_BRIDGE) endpoints.add(PortalConfig.BRIDGE_URL)
        endpoints.add(apiUrl)

        var result: JSONObject? = null
        var error: String? = null
        for (i in endpoints.indices) {
            val (json, err) = roundTrip(endpoints[i], body)
            result = json
            error = err
            if (json != null) break
            if (i == endpoints.lastIndex) break
            if (isReadTimeout(err)) break
            if (!isTransportError(err)) break
        }

        val json = result ?: throw ApiException(error ?: "Request failed")
        if (!json.optBoolean("ok", false)) {
            val msg = json.optString("error", "Request failed")
            if (msg == "Session expired") BotSession.clear()
            throw ApiException(msg)
        }
        return json
    }

    // -----------------------------------------------------------------------
    // Transport
    // -----------------------------------------------------------------------

    /**
     * POSTs [payload] to the bridge. The direct bridge is tried first (same
     * JSON protocol as `api.php`); when it cannot be reached the request
     * transparently falls back to the HTTPS PHP endpoint, so the app keeps
     * working on networks that block the bridge port.
     */
    private fun post(payload: JSONObject, token: String?, cb: Callback) {
        val body = payload.toString()
        worker.execute {
            val endpoints = ArrayList<String>(2)
            if (PortalConfig.USE_DIRECT_BRIDGE) endpoints.add(PortalConfig.BRIDGE_URL)
            endpoints.add(apiUrl)

            var result: JSONObject? = null
            var error: String? = null
            for (i in endpoints.indices) {
                val (json, err) = roundTrip(endpoints[i], body)
                result = json
                error = err
                if (json != null) break
                if (i == endpoints.lastIndex) break
                // A read timeout means the backend itself is busy; both hops
                // talk to the same bot, so failing over would only double the
                // wait. Retry the other endpoint only for connection failures.
                if (isReadTimeout(err)) break
                if (!isTransportError(err)) break
            }

            if (result != null && !result.optBoolean("ok", false)) {
                error = result.optString("error", "Request failed")
                // Never hand an error body to callers as data: parsing
                // {"ok":false,...} as a state/leaderboard reply used to wipe
                // the current numbers/events and paint empty boards.
                result = null
                // A dead session should send the user back to the login screen.
                if (error == "Session expired") BotSession.clear()
            }

            val finalBody = result
            val finalError = error
            main.post { cb.onResult(finalBody, finalError) }
        }
    }

    /**
     * One HTTP round-trip. The connection is intentionally left open (no
     * `disconnect()`) so HttpURLConnection returns it to the keep-alive pool and
     * the next action reuses the TCP/TLS connection instead of paying a fresh
     * handshake.
     */
    private fun roundTrip(url: String, body: String): Pair<JSONObject?, String?> {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6_000
                readTimeout = 15_000
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "keep-alive")
                setRequestProperty("X-TelePulse-App", PortalConfig.APP_TAG)
                setRequestProperty("X-App-Version-Code", PortalConfig.VERSION_CODE.toString())
                setRequestProperty("X-App-Version-Name", PortalConfig.VERSION_NAME)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }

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
                Pair(null, "Empty response (HTTP $code)")
            } else {
                val json = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    null
                }
                if (json != null) {
                    Pair(json, null)
                } else {
                    val msg = when {
                        code == 404 -> "Web endpoint not found (HTTP 404) — check the deploy"
                        code >= 500 -> "Server error (HTTP $code)"
                        else -> "Bad server response (HTTP $code)"
                    }
                    Pair(null, msg)
                }
            }
        } catch (t: Throwable) {
            Pair(null, t.message ?: t.javaClass.simpleName)
        }
    }

    /** A connected request that the backend did not answer in time. */
    private fun isReadTimeout(message: String?): Boolean {
        val e = message?.lowercase().orEmpty()
        return (e.contains("read timed out") || e.contains("read timeout")) &&
            !e.contains("connect")
    }

    /** True when [message] describes a hop that failed before a real answer. */
    private fun isTransportError(message: String?): Boolean {
        val e = message?.lowercase().orEmpty()
        return e.contains("timeout") || e.contains("timed out") ||
            e.contains("unable to resolve") || e.contains("connect") ||
            e.contains("network") || e.contains("socket") ||
            e.contains("empty response") || e.contains("bad server response") ||
            e.contains("broken pipe") || e.contains("reset") ||
            e.contains("refused") || e.contains("unreachable")
    }
}
