package com.telepulse.portal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thin WebView host for the SMS HUB portal.
 *
 * Native responsibilities: load the remote portal, expose the
 * [PortalBridge] JavaScript interface, show splash/offline overlays, apply the
 * light/dark theme, register a connectivity callback and drive the back stack.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var splashOverlay: LinearLayout
    private lateinit var offlineOverlay: LinearLayout

    /** Portal base URL, cached from [PortalConfig.PORTAL_URL]. */
    internal val portalUrl: String = PortalConfig.PORTAL_URL

    /** Lower-cased host of the portal, used to keep same-host nav in the WebView. */
    internal val portalHost: String by lazy {
        (android.net.Uri.parse(portalUrl).host ?: "").lowercase()
    }

    /** Telemetry tag sent to the backend via headers + the JS bridge. */
    private val appTag: String = PortalConfig.APP_TAG

    /** Cached bot id / name from the bundled brand asset. */
    private var botId: String = ""
    private var botName: String = ""

    /** Current theme, "dark" or "light". */
    private var appTheme: String = PortalConfig.THEME_DARK

    /** True once the portal told us a session is live (keeps the service up). */
    private var sessionActive: Boolean = false

    /** Set when the theme changed since the last stop, so the icon alias swaps. */
    private var themeDirty: Boolean = false

    /** True after the first successful page load; enables native resume events. */
    private var pageReady: Boolean = false

    /**
     * False when [onCreate] bailed out early (no pairing token, so the WebView
     * was never inflated). The `webView` lateinit fields are unusable then, and
     * [onDestroy] must not touch them.
     */
    private var viewReady: Boolean = false

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** Guard so only one update download runs at a time. */
    private val updateInFlight = AtomicBoolean(false)

    /** Timestamp of the last back press (double-tap to exit). */
    private var lastBackPressMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The portal needs an identity. Without a pairing token the WebView can
        // only render api.php's 401 ("Open this app from Telegram"), so send the
        // user to the pairing screen first.
        BotSession.attach(this)
        if (!BotSession.isSignedIn()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        readBrandAsset()

        Notifications.ensureChannels(this)

        appTheme = getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE)
            .getString(PortalConfig.KEY_APP_THEME, PortalConfig.THEME_DARK)
            ?: PortalConfig.THEME_DARK

        webView = findViewById(R.id.portal_webview)
        splashOverlay = findViewById(R.id.splash_overlay)
        offlineOverlay = findViewById(R.id.offline_overlay)
        // Only now are the lateinit views safe to touch from lifecycle code.
        viewReady = true

        findViewById<Button>(R.id.btn_retry).setOnClickListener { onRetryClicked() }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            // Original passes 1 => MIXED_CONTENT_NEVER_ALLOW.
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false

            val baseUa = userAgentString ?: ""
            // base UA + optional " TelePulseAndroid/1" + " SMSHUB/1.0.3"
            var suffix = ""
            if (!baseUa.contains(PortalConfig.APP_TAG)) {
                suffix = " " + PortalConfig.APP_TAG
            }
            userAgentString = baseUa + suffix + PortalConfig.UA_SUFFIX
        }

        webView.addJavascriptInterface(PortalBridge(this), PortalConfig.BRIDGE_NAME)
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = PortalWebViewClient()

        onBackPressedDispatcher.addCallback(this, backCallback)
        registerNetworkCallback()

        applyTheme(appTheme, false)

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
            val current = webView.url
            if (current != null && current.isNotBlank()) {
                splashOverlay.visibility = View.GONE
                pageReady = true
            } else {
                loadPortal()
            }
        } else {
            loadPortal()
        }
    }

    // ---------------------------------------------------------------------
    // Portal loading / headers
    // ---------------------------------------------------------------------

    /** Loads the portal root with the TelePulse identification headers. */
    private fun loadPortal() {
        val headers = mapOf(
            "X-TelePulse-App" to appTag,
            "X-App-Version-Code" to PortalConfig.VERSION_CODE.toString(),
            "X-App-Version-Name" to PortalConfig.VERSION_NAME
        )
        webView.loadUrl("$portalUrl/", headers)
    }

    // ---------------------------------------------------------------------
    // Brand asset
    // ---------------------------------------------------------------------

    private fun readBrandAsset() {
        try {
            assets.open(PortalConfig.BRAND_ASSET).use { input ->
                val text = BufferedReader(InputStreamReader(input), 8192).use { reader ->
                    val out = StringBuilder()
                    val buf = CharArray(8192)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        out.append(buf, 0, n)
                    }
                    out.toString()
                }
                val json = JSONObject(text)
                botId = json.optString("botId", "").trim()
                botName = json.optString("botName", "").trim()
            }
        } catch (t: Throwable) {
            botId = ""
            botName = ""
        }
    }

    // ---------------------------------------------------------------------
    // Theme
    // ---------------------------------------------------------------------

    /**
     * Applies [newTheme] ("light" or "dark") to the chrome and overlays.
     * Mirrors the original: bar colours, overlay backgrounds, logo + text tint.
     *
     * [fromUser] is true only when the web app asked for the change
     * (`TelePulseNative.setTheme`); it gates the launcher-icon alias swap.
     */
    internal fun applyTheme(newTheme: String, fromUser: Boolean) {
        val light = newTheme.equals(PortalConfig.THEME_LIGHT, ignoreCase = true)
        val effective = if (light) PortalConfig.THEME_LIGHT else PortalConfig.THEME_DARK

        // Only flag an icon-alias swap for an explicit request that actually
        // changes the stored theme (mirrors the original's equals()).
        if (fromUser && !effective.equals(appTheme)) {
            themeDirty = true
        }
        appTheme = effective

        getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE).edit()
            .putString(PortalConfig.KEY_APP_THEME, effective)
            .apply()

        val barColor = Color.parseColor(if (light) "#EAE0D2" else "#16131A")
        val titleColor = Color.parseColor(if (light) "#1F1A17" else "#FAF3EB")
        val mutedColor = Color.parseColor(if (light) "#7D5E4C" else "#B49B8F")

        window.statusBarColor = barColor
        window.navigationBarColor = barColor

        findViewById<View>(R.id.root_container)?.setBackgroundColor(barColor)
        splashOverlay.setBackgroundColor(barColor)

        findViewById<ImageView>(R.id.splash_logo)?.setImageResource(
            if (light) R.mipmap.ic_launcher_light else R.mipmap.ic_launcher_dark
        )
        findViewById<TextView>(R.id.splash_title)?.setTextColor(titleColor)
        findViewById<TextView>(R.id.splash_tagline)?.setTextColor(mutedColor)

        val lightBars = light
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    // ---------------------------------------------------------------------
    // Connectivity
    // ---------------------------------------------------------------------

    private fun registerNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = NetworkRequest.Builder()
            // Original uses capability 12 (NET_CAPABILITY_NOT_RESTRICTED).
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Original only re-notifies the web app; it does not reload.
                if (pageReady) {
                    runOnUiThread { notifyNativeResume("network") }
                }
            }
        }
        cm.registerNetworkCallback(request, callback)
        networkCallback = callback
    }

    // ---------------------------------------------------------------------
    // Back handling
    // ---------------------------------------------------------------------

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            // No WebView when the activity is on its way to the pairing screen.
            if (!viewReady) {
                finish()
                return
            }
            if (webView.canGoBack()) {
                webView.goBack()
                return
            }
            if (sessionActive) {
                moveTaskToBack(true)
                return
            }
            val now = System.currentTimeMillis()
            if (now - lastBackPressMs < 1800) {
                finish()
            } else {
                lastBackPressMs = now
                android.widget.Toast.makeText(
                    this@MainActivity, "Press back again to exit", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // ---------------------------------------------------------------------
    // Bridge support hooks
    // ---------------------------------------------------------------------

    /**
     * Emits an update-progress event to the web app:
     * `window.__onAppUpdateProgress(percent, status, message)`.
     *
     * Note the argument order — the original passes the percentage first.
     */
    internal fun postUpdateProgress(status: String, message: String, percent: Int) {
        if (isFinishing || isDestroyed || !viewReady) return
        val js = "if(window.__onAppUpdateProgress){window.__onAppUpdateProgress(" +
            "$percent,${JSONObject.quote(status)},${JSONObject.quote(message)});}"
        runOnUiThread {
            if (!isFinishing && !isDestroyed && viewReady) webView.evaluateJavascript(js, null)
        }
    }

    /** Launches the system package installer for a freshly downloaded APK. */
    internal fun launchInstaller(apkFile: java.io.File) {
        runOnUiThread { ApkInstaller.install(this, apkFile) }
    }

    /** Bot id cached from the bundled brand asset (may be empty). */
    internal fun botIdValue(): String = botId

    /** Bot name cached from the bundled brand asset (may be empty). */
    internal fun botNameValue(): String = botName

    /**
     * Enables/disables the live-session state driven from the web app.
     * When active the keep-alive service starts (and POST_NOTIFICATIONS is
     * requested on API 33+); when inactive the service stops.
     */
    internal fun setSessionActive(active: Boolean, name: String) {
        sessionActive = active
        runOnUiThread {
            if (active) {
                requestNotificationPermissionIfNeeded()
                PortalKeepAliveService.start(applicationContext, name)
            } else {
                PortalKeepAliveService.stop(applicationContext)
            }
        }
    }

    /** Claims the single update slot; returns false when a download is running. */
    internal fun beginUpdate(): Boolean = updateInFlight.compareAndSet(false, true)

    /** Releases the update slot. */
    internal fun endUpdate() {
        updateInFlight.set(false)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
    }

    private fun onRetryClicked() {
        offlineOverlay.visibility = View.GONE
        splashOverlay.visibility = View.VISIBLE
        loadPortal()
    }

    // ---------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        if (viewReady) {
            webView.onResume()
            webView.resumeTimers()
        }
        if (viewReady && pageReady) {
            runOnUiThread { notifyNativeResume("resume") }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        runOnUiThread { notifyNativeResume("intent") }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (viewReady) webView.saveState(outState)
    }

    override fun onStop() {
        super.onStop()
        if (themeDirty) {
            themeDirty = false
            swapLauncherAlias(appTheme.equals(PortalConfig.THEME_LIGHT, ignoreCase = true))
        }
    }

    override fun onDestroy() {
        networkCallback?.let { cb ->
            (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                ?.unregisterNetworkCallback(cb)
        }
        networkCallback = null

        if (sessionActive) {
            PortalKeepAliveService.stop(applicationContext)
        }

        if (viewReady) {
            webView.removeJavascriptInterface(PortalConfig.BRIDGE_NAME)
            webView.destroy()
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------

    /** Emits the native-resume event consumed by the web app. */
    internal fun notifyNativeResume(source: String) {
        if (isFinishing || isDestroyed || !viewReady) return
        val js = "if(window.__onNativeResume){window.__onNativeResume(${JSONObject.quote(source)});}"
        webView.evaluateJavascript(js, null)
    }

    /**
     * Resolves a pending `TelePulseNative.apiCallAsync` request in the page by
     * calling `window.__onApiResult(requestId, json)`.
     */
    internal fun dispatchApiResult(requestId: String, json: String) {
        if (isFinishing || isDestroyed || !viewReady) return
        runOnUiThread {
            if (isFinishing || isDestroyed || !viewReady) return@runOnUiThread
            val js = "if(window.__onApiResult){window.__onApiResult(" +
                "${JSONObject.quote(requestId)},${JSONObject.quote(json)});}"
            webView.evaluateJavascript(js, null)
        }
    }

    /**
     * Enables the matching launcher activity-alias so the app icon reflects the
     * active theme, and disables the other one.
     */
    private fun swapLauncherAlias(light: Boolean) {
        val pm = packageManager
        val pkg = packageName
        val dark = ComponentName(pkg, PortalConfig.ALIAS_DARK)
        val lightAlias = ComponentName(pkg, PortalConfig.ALIAS_LIGHT)

        val darkState = pm.getComponentEnabledSetting(dark)
        val lightState = pm.getComponentEnabledSetting(lightAlias)
        // Original counts DEFAULT (0) or ENABLED (1) as "on" for the dark alias.
        val darkEnabled = darkState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            darkState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val lightEnabled = lightState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        if (light && !lightEnabled) {
            pm.setComponentEnabledSetting(
                lightAlias, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            pm.setComponentEnabledSetting(
                dark, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        } else if (!light && !darkEnabled) {
            pm.setComponentEnabledSetting(
                dark, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            pm.setComponentEnabledSetting(
                lightAlias, PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    /** WebViewClient that drives the splash/offline overlays. */
    private inner class PortalWebViewClient : WebViewClient() {

        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            pageReady = true
            splashOverlay.visibility = View.GONE
        }

        override fun onReceivedError(
            view: WebView,
            request: android.webkit.WebResourceRequest,
            error: android.webkit.WebResourceError
        ) {
            super.onReceivedError(view, request, error)
            if (request.isForMainFrame) {
                splashOverlay.visibility = View.GONE
                offlineOverlay.visibility = View.VISIBLE
            }
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: android.webkit.WebResourceRequest,
            errorResponse: android.webkit.WebResourceResponse
        ) {
            super.onReceivedHttpError(view, request, errorResponse)
            if (request.isForMainFrame && errorResponse.statusCode >= 500) {
                splashOverlay.visibility = View.GONE
                offlineOverlay.visibility = View.VISIBLE
            }
        }

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: android.webkit.WebResourceRequest
        ): Boolean {
            val uri = request.url ?: return true
            val scheme = (uri.scheme ?: "").lowercase()
            val host = (uri.host ?: "").lowercase()

            // Keep same-host https navigation inside the portal WebView.
            if (scheme == "https" && host.isNotEmpty() && host == portalHost) {
                return false
            }

            // Only these schemes are handed to the OS; anything else is ignored
            // (matches the original's when-block).
            if (scheme == "https" || scheme == "tg" || scheme == "mailto") {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (t: Throwable) {
                    // No activity can handle the URI; leave it to the WebView.
                }
            }
            return true
        }
    }
}
