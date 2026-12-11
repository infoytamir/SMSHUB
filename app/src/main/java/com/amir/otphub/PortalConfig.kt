package com.amir.otphub

/**
 * Central configuration for the native SMS HUB app.
 *
 * The UI is fully native (bottom-nav + four product screens) driven by
 * [BotApi]; the remote web app is only used as the JSON endpoint. Credentials
 * are never stored here: the pairing token lives in [BotSession].
 */
object PortalConfig {

    /**
     * Base URL of the remote API host.
     *
     * Points at the owner's Telegram Mini App deployment (the same backend
     * that `miniapp/public/api.php` in the bot repo serves). Change this if the
     * app is moved to another host.
     */
    const val PORTAL_URL = "https://dracosms.com"

    /** Value sent in the X-TelePulse-App header. */
    const val APP_TAG = "TelePulseAndroid/1"

    /**
     * Path of the PHP endpoint that fronts the bot bridge, appended to
     * [PORTAL_URL]. Credentials are never stored here: the pairing token
     * lives in [BotSession].
     */
    const val API_PATH = "/api.php"

    /**
     * Direct bridge endpoint (the Python service behind `api.php`).
     *
     * Talking to it directly removes the PHP hop plus one public-internet
     * round-trip, which is most of the app's first-load latency. It uses the
     * same JSON protocol and the same bearer token; [USE_DIRECT_BRIDGE] keeps
     * `api.php` as an automatic fallback when this host is unreachable.
     */
    const val BRIDGE_URL = "http://162.35.28.11:20003/rpc"
    const val USE_DIRECT_BRIDGE = true

    /** Server-side Telegram avatar proxy (keeps the bot token secret). */
    const val AVATAR_PATH = "/avatar.php"

    /** Bot command the user sends to confirm a pairing code. */
    const val LOGIN_COMMAND = "login"

    const val VERSION_CODE = 29
    const val VERSION_NAME = "1.9.0"

    /** SharedPreferences file + theme key. */
    const val PREFS = "smshub_prefs"
    const val KEY_APP_THEME = "app_theme"
    const val THEME_DARK = "dark"
    const val THEME_LIGHT = "light"

    /** Asset holding cached bot branding (id + name). */
    const val BRAND_ASSET = "bot_brand.json"

    /** Activity-alias names toggled to switch the launcher icon theme. */
    const val ALIAS_DARK = "com.amir.otphub.LauncherDark"
    const val ALIAS_LIGHT = "com.amir.otphub.LauncherLight"

    /** Notification channels. */
    const val CHANNEL_OTP = "smshub_otp_alerts"
    const val CHANNEL_OTP_NAME = "Incoming OTP Alerts"
    const val CHANNEL_OTP_DESC =
        "Instant heads-up alerts with 1-tap Copy when an OTP arrives in background."

    const val CHANNEL_SERVICE = "smshub_live_service"
    const val CHANNEL_SERVICE_NAME = "Live OTP Connection"
    const val CHANNEL_SERVICE_DESC =
        "Keeps SMS HUB live OTP feed active while switching between apps."

    /** Broadcast actions. */
    const val ACTION_COPY_OTP = "com.amir.otphub.action.COPY_OTP"
    const val ACTION_START_KEEPALIVE = "com.amir.otphub.action.START_KEEPALIVE"
    const val ACTION_STOP_KEEPALIVE = "com.amir.otphub.action.STOP_KEEPALIVE"

    /** FileProvider authority + update cache folder. */
    const val FILE_PROVIDER_AUTHORITY = "com.amir.otphub.fileprovider"
    const val UPDATE_DIR = "updates"
}
