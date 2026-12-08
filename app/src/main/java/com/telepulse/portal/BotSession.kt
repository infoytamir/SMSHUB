package com.telepulse.portal

import android.content.Context

/**
 * Persists the pairing token minted by the bot.
 *
 * The token is a 40-hex bearer value bound to one Telegram account; it is
 * long-lived (the bot keeps it for a year) and is revoked server-side when it
 * is removed from `data/miniapp_logins.json`.
 */
object BotSession {

    private const val PREFS = "smshub_session"
    private const val KEY_TOKEN = "pairing_token"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Application context, set once from [MainActivity.onCreate]. */
    private var appContext: Context? = null

    /** Called from the activity so the object helpers can read prefs. */
    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    /** The stored token, or "" when signed out. */
    fun token(): String {
        val ctx = appContext ?: return ""
        return prefs(ctx).getString(KEY_TOKEN, "").orEmpty()
    }

    fun isSignedIn(): Boolean = token().length == 40

    fun setToken(token: String) {
        val ctx = appContext ?: return
        prefs(ctx).edit().putString(KEY_TOKEN, token).apply()
    }

    fun clear() {
        val ctx = appContext ?: return
        prefs(ctx).edit().remove(KEY_TOKEN).apply()
    }
}
