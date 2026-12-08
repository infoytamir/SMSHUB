package com.telepulse.portal

/**
 * Central configuration for the SMS HUB portal shell.
 *
 * The portal is a thin WebView wrapper: the actual UI/services live on the
 * remote web app, and the native side only supplies the bridge, notifications,
 * keep-alive and updater primitives.
 */
object PortalConfig {

    /**
     * Remote portal base URL. A "/" is appended before loading.
     *
     * Points at the owner's Telegram Mini App deployment (the same frontend
     * that `miniapp/public/` in the bot repo serves). Change this if the app is
     * moved to another host.
     */
    const val PORTAL_URL = "https://dracosms.com"

    /** User-Agent suffix appended to the WebView default UA. */
    const val UA_SUFFIX = " SMSHUB/1.0.3"

    /** Value sent in the X-TelePulse-App header and returned by the bridge. */
    const val APP_TAG = "TelePulseAndroid/1"

    /**
     * Path of the PHP endpoint that fronts the bot bridge, appended to
     * [PORTAL_URL]. Credentials are never stored here: the pairing token
     * lives in [BotSession].
     */
    const val API_PATH = "/api.php"

    /** Bot command the user sends to confirm a pairing code. */
    const val LOGIN_COMMAND = "login"

    /** Name the JS bridge is registered under (window.<name>). */
    const val BRIDGE_NAME = "TelePulseNative"

    const val VERSION_CODE = 3
    const val VERSION_NAME = "1.0.3"

    /** SharedPreferences file + theme key. */
    const val PREFS = "smshub_prefs"
    const val KEY_APP_THEME = "app_theme"
    const val THEME_DARK = "dark"
    const val THEME_LIGHT = "light"

    /** Asset holding cached bot branding (id + name). */
    const val BRAND_ASSET = "bot_brand.json"

    /** Activity-alias names toggled to switch the launcher icon theme. */
    const val ALIAS_DARK = "com.telepulse.portal.LauncherDark"
    const val ALIAS_LIGHT = "com.telepulse.portal.LauncherLight"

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
    const val ACTION_COPY_OTP = "com.telepulse.portal.action.COPY_OTP"
    const val ACTION_START_KEEPALIVE = "com.telepulse.portal.action.START_KEEPALIVE"
    const val ACTION_STOP_KEEPALIVE = "com.telepulse.portal.action.STOP_KEEPALIVE"

    /** FileProvider authority + update cache folder. */
    const val FILE_PROVIDER_AUTHORITY = "com.nmzone.smshub.fileprovider"
    const val UPDATE_DIR = "updates"
}
