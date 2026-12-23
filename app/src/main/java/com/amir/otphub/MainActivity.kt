package com.amir.otphub

import android.app.AlertDialog
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListAdapter
import android.widget.ListView
import android.widget.SimpleAdapter
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.amir.otphub.screens.AutomationScreen
import com.amir.otphub.screens.GetNumberScreen
import com.amir.otphub.screens.HistoryScreen
import com.amir.otphub.screens.LeaderboardScreen
import com.amir.otphub.screens.PaymentScreen
import com.amir.otphub.screens.ProfileScreen
import com.amir.otphub.screens.SettingsScreen
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.HashMap
import java.util.ArrayList

/**
 * Native host for SMS HUB.
 *
 * The four product screens (Get Number, History, Payment, Leaderboard) are
 * rendered with plain Android views driven by [BotApi]; the original app was a
 * thin WebView shell, and this class replaces it with a real bottom-navigation
 * UI that talks straight to the bot's mini-app bridge.
 */
class MainActivity : AppCompatActivity(), ShellHost {

    // ---- Shell chrome ---------------------------------------------------
    private lateinit var content: ViewGroup
    private lateinit var skeletonOverlay: View
    private var skeletonRunning = false
    private lateinit var connDot: View
    private lateinit var connHalo: View
    private lateinit var connText: TextView

    /** True while the "Live" pulse animation is running. */
    private var livePulseOn = false
    private lateinit var brandName: TextView
    private lateinit var brandAvatar: ImageView

    // ---- Sidebar drawer -------------------------------------------------
    private lateinit var drawerRoot: View
    private lateinit var drawerPanel: View
    private lateinit var drawerName: TextView
    private lateinit var drawerUsername: TextView
    private lateinit var drawerBalance: TextView
    private lateinit var drawerAvatar: ImageView
    private lateinit var drawerAvatarLetter: TextView
    private var drawerOpen = false

    private val navItems = LinkedHashMap<Int, Pair<View, Pair<ImageView, TextView>>>()
    private val navPills = LinkedHashMap<Int, View>()

    // ---- Screens --------------------------------------------------------
    private lateinit var getNumber: GetNumberScreen
    private lateinit var history: HistoryScreen
    private lateinit var payment: PaymentScreen
    private lateinit var leaderboard: LeaderboardScreen
    private lateinit var settings: SettingsScreen
    private lateinit var profile: ProfileScreen
    private lateinit var automation: AutomationScreen

    private var currentTab = TAB_NUMBER

    // ---- Cached data ----------------------------------------------------
    private var user = User()
    private var config = AppConfig()
    private var services = listOf<Service>()
    private var active = listOf<ActiveNumber>()
    private var events = listOf<OtpEvent>()
    private var board = LeaderBoard()
    private var selectedService: Service? = null
    private var selectedCountry: Country? = null

    /** True after the first successful load; gates the offline overlay. */
    private var loadedOnce = false

    /** True when a previous snapshot was restored from disk. */
    private var hasCachedState = false
    /** Guards against overlapping state requests. */
    private var stateInFlight = false
    private var lastRefreshStartMs = 0L

    private val pollHandler = Handler(Looper.getMainLooper())
    private val pollTask = object : Runnable {
        override fun run() {
            refreshState(silent = true)
            pollHandler.postDelayed(this, pollDelay())
        }
    }

    /**
     * 10s while a number is waiting for its code, 30s otherwise — an incoming
     * OTP then lands in the "Wait" slot within seconds without hammering the
     * bridge when nothing is allocated.
     */
    private fun pollDelay(): Long = if (active.isNotEmpty()) 10_000L else 30_000L

    private lateinit var offlineOverlay: View

    /** Last time the back button was pressed (double-tap to exit). */
    private var lastBackPressMs = 0L

    private var appTheme = PortalConfig.THEME_DARK

    /** Set when the theme changed, so the launcher alias is swapped in onStop. */
    private var themeSwapPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        BotSession.attach(this)
        if (!BotSession.isSignedIn()) {
            startActivity(android.content.Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)
        Notifications.ensureChannels(this)

        content = findViewById(R.id.screen_host)
        skeletonOverlay = findViewById(R.id.skeleton_overlay)
        connDot = findViewById(R.id.conn_dot)
        connHalo = findViewById(R.id.conn_halo)
        connText = findViewById(R.id.conn_text)
        brandName = findViewById(R.id.brand_name)
        brandAvatar = findViewById(R.id.brand_avatar)
        offlineOverlay = findViewById(R.id.offline_overlay)

        appTheme = getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE)
            .getString(PortalConfig.KEY_APP_THEME, PortalConfig.THEME_DARK) ?: PortalConfig.THEME_DARK

        // Screens
        getNumber = GetNumberScreen(this)
        history = HistoryScreen(this)
        payment = PaymentScreen(this)
        leaderboard = LeaderboardScreen(this)
        settings = SettingsScreen(this)
        profile = ProfileScreen(this)
        automation = AutomationScreen(this)

        registerNav()
        findViewById<ImageButton>(R.id.btn_refresh).setOnClickListener { refreshAll() }
        findViewById<ImageButton>(R.id.btn_theme).setOnClickListener { toggleTheme() }
        findViewById<ImageButton>(R.id.btn_menu).setOnClickListener { toggleDrawer() }
        findViewById<Button>(R.id.btn_retry).setOnClickListener {
            offlineOverlay.visibility = View.GONE
            refreshAll()
        }
        setupDrawer()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerOpen) {
                    closeDrawer()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 1800) {
                    finish()
                } else {
                    lastBackPressMs = now
                    Ui.toast(this@MainActivity, "Press back again to exit")
                }
            }
        })

        applyTheme(appTheme)
        setConnected(false)
        restoreCachedCatalog()
        restoreCachedState()
        selectTab(TAB_NUMBER)
        if (!hasCachedState) showSkeleton()
        refreshAll()
    }

    // ---------------------------------------------------------------------
    // Navigation
    // ---------------------------------------------------------------------

    private fun registerNav() {
        navItems[R.id.nav_number] =
            findViewById<View>(R.id.nav_number)!! to (findViewById<ImageView>(R.id.nav_number_icon)!! to
                findViewById<TextView>(R.id.nav_number_label))
        navItems[R.id.nav_history] =
            findViewById<View>(R.id.nav_history)!! to (findViewById<ImageView>(R.id.nav_history_icon)!! to
                findViewById<TextView>(R.id.nav_history_label))
        navItems[R.id.nav_payment] =
            findViewById<View>(R.id.nav_payment)!! to (findViewById<ImageView>(R.id.nav_payment_icon)!! to
                findViewById<TextView>(R.id.nav_payment_label))
        navItems[R.id.nav_leaderboard] =
            findViewById<View>(R.id.nav_leaderboard)!! to (findViewById<ImageView>(R.id.nav_leaderboard_icon)!! to
                findViewById<TextView>(R.id.nav_leaderboard_label))

        navPills[R.id.nav_number] = findViewById(R.id.nav_number_pill)
        navPills[R.id.nav_history] = findViewById(R.id.nav_history_pill)
        navPills[R.id.nav_payment] = findViewById(R.id.nav_payment_pill)
        navPills[R.id.nav_leaderboard] = findViewById(R.id.nav_leaderboard_pill)

        val listener = View.OnClickListener { v ->
            when (v.id) {
                R.id.nav_number -> selectTab(TAB_NUMBER)
                R.id.nav_history -> selectTab(TAB_HISTORY)
                R.id.nav_payment -> selectTab(TAB_PAYMENT)
                R.id.nav_leaderboard -> selectTab(TAB_LEADERBOARD)
            }
        }
        navItems.values.forEach { (container, _) -> container.setOnClickListener(listener) }
    }

    private fun selectTab(tab: Int) {
        if (tab == TAB_SETTINGS) {
            showSettings()
            return
        }
        currentTab = tab
        content.removeAllViews()
        val view = when (tab) {
            TAB_HISTORY -> history.view
            TAB_PAYMENT -> payment.view
            TAB_LEADERBOARD -> leaderboard.view
            else -> getNumber.view
        }
        content.addView(view)
        animateScreenIn(view)
        paintNav()
        when (tab) {
            TAB_NUMBER -> getNumber.refresh()
            TAB_HISTORY -> history.refresh()
            TAB_PAYMENT -> payment.refresh()
            TAB_LEADERBOARD -> leaderboard.refresh()
        }
    }

    /** New tabs fade and lift into place instead of snapping. */
    private fun animateScreenIn(view: View) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = Ui.dp(this, 14).toFloat()
        view.animate()
            .alpha(1f).translationY(0f)
            .setDuration(250)
            .setInterpolator(DecelerateInterpolator(1.7f))
            .start()
    }

    private fun showSkeleton() {
        if (skeletonRunning || loadedOnce) return
        skeletonRunning = true
        Skeleton.start(skeletonOverlay as ViewGroup)
    }

    private fun hideSkeleton() {
        if (!skeletonRunning) return
        skeletonRunning = false
        Skeleton.stop(skeletonOverlay as ViewGroup)
    }

    private fun paintNav() {
        val active = if (appTheme == PortalConfig.THEME_LIGHT) Color.parseColor("#1F1A17") else Color.parseColor("#F2743F")
        val inactive = if (appTheme == PortalConfig.THEME_LIGHT) Color.parseColor("#7D5E4C") else Color.parseColor("#A6988D")
        val map = mapOf(
            R.id.nav_number to TAB_NUMBER,
            R.id.nav_history to TAB_HISTORY,
            R.id.nav_payment to TAB_PAYMENT,
            R.id.nav_leaderboard to TAB_LEADERBOARD,
        )
        navItems.forEach { (id, pair) ->
            val on = map[id] == currentTab
            val (icon, label) = pair.second
            icon.imageTintList = ColorStateList.valueOf(if (on) active else inactive)
            label.setTextColor(if (on) active else inactive)
            val pill = navPills[id]
            pill?.visibility = if (on) View.VISIBLE else View.INVISIBLE
            if (on && pill != null) {
                pill.animate().cancel()
                pill.scaleX = 0.55f
                pill.scaleY = 0.55f
                pill.animate().scaleX(1f).scaleY(1f)
                    .setDuration(220)
                    .setInterpolator(OvershootInterpolator(2.2f))
                    .start()
            }
        }
    }

    private fun showSettings() {
        content.removeAllViews()
        content.addView(settings.view)
        animateScreenIn(settings.view)
        settings.refresh()
    }

    private fun showProfile() {
        content.removeAllViews()
        content.addView(profile.view)
        animateScreenIn(profile.view)
        profile.refresh()
    }

    private fun showAutomation() {
        content.removeAllViews()
        content.addView(automation.view)
        animateScreenIn(automation.view)
        automation.openAppsList()
        automation.refresh()
    }

    // ---------------------------------------------------------------------
    // Sidebar drawer
    // ---------------------------------------------------------------------

    private fun setupDrawer() {
        drawerRoot = findViewById(R.id.drawer_root)
        drawerPanel = findViewById(R.id.drawer_panel)
        drawerName = findViewById(R.id.drawer_name)
        drawerUsername = findViewById(R.id.drawer_username)
        drawerBalance = findViewById(R.id.drawer_balance)
        drawerAvatar = findViewById(R.id.drawer_avatar)
        drawerAvatarLetter = findViewById(R.id.drawer_avatar_letter)

        findViewById<View>(R.id.drawer_scrim).setOnClickListener { closeDrawer() }
        findViewById<View>(R.id.drawer_close).setOnClickListener { closeDrawer() }
        findViewById<View>(R.id.drawer_profile).setOnClickListener {
            closeDrawer()
            showProfile()
        }
        findViewById<View>(R.id.drawer_settings).setOnClickListener {
            closeDrawer()
            showSettings()
        }
        findViewById<View>(R.id.drawer_theme).setOnClickListener {
            closeDrawer()
            toggleTheme()
        }
        findViewById<View>(R.id.drawer_automation).setOnClickListener {
            closeDrawer()
            showAutomation()
        }
        findViewById<View>(R.id.drawer_bot).setOnClickListener {
            closeDrawer()
            openBot()
        }
        findViewById<View>(R.id.drawer_signout).setOnClickListener {
            closeDrawer()
            signOut()
        }
        populateDrawer()
    }

    private fun toggleDrawer() {
        if (drawerOpen) closeDrawer() else openDrawer()
    }

    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        populateDrawer()
        drawerRoot.animate().cancel()
        drawerRoot.visibility = View.VISIBLE
        drawerRoot.alpha = 0f
        drawerRoot.animate().alpha(1f).setDuration(150).start()
        drawerPanel.animate().cancel()
        drawerPanel.translationX = -Ui.dp(this, 28).toFloat()
        drawerPanel.animate().translationX(0f).setDuration(190).start()

        // Menu rows glide in just behind the panel for a softer entrance.
        val rows = listOf(
            R.id.drawer_profile, R.id.drawer_settings,
            R.id.drawer_theme, R.id.drawer_automation, R.id.drawer_bot, R.id.drawer_signout
        )
        rows.forEachIndexed { index, id ->
            val row = findViewById<View>(id)
            row.animate().cancel()
            row.alpha = 0f
            row.translationX = -Ui.dp(this, 16).toFloat()
            row.animate().alpha(1f).translationX(0f)
                .setStartDelay(70L + index * 38L)
                .setDuration(210)
                .start()
        }
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        drawerRoot.animate().cancel()
        drawerRoot.animate().alpha(0f).setDuration(130).withEndAction {
            drawerRoot.visibility = View.GONE
        }.start()
    }

    /** Fills the sidebar header with the signed-in user and the bot branding. */
    private fun populateDrawer() {
        if (!::drawerName.isInitialized) return
        val name = user.firstName.ifBlank {
            user.username.ifBlank { getString(R.string.app_name) }
        }
        drawerName.text = name
        drawerUsername.text = if (user.username.isNotBlank()) "@${user.username}" else ""
        drawerUsername.visibility = if (user.username.isNotBlank()) View.VISIBLE else View.GONE

        val hasBalance = user.id > 0L
        drawerBalance.visibility = if (hasBalance) View.VISIBLE else View.GONE
        findViewById<View>(R.id.drawer_balance_card).visibility =
            if (hasBalance) View.VISIBLE else View.GONE
        if (hasBalance) {
            drawerBalance.text = Ui.money(symbol(), user.balance) +
                "  ·  " + config.currency.ifBlank { "" }
        }

        // Letter avatar sits behind the photo; a loaded photo covers it.
        drawerAvatarLetter.text = name.trim().take(1).uppercase().ifBlank { "U" }
        drawerAvatar.visibility = View.VISIBLE
        val proxy = Ui.avatarProxy(user.id, user.username)
        val primary = proxy.ifBlank { user.photoUrl }
        val second = user.photoUrl.takeIf { proxy.isNotBlank() && it.isNotBlank() }
        Images.loadCircle(primary, drawerAvatar, 0, second, user.displayName)

        applyBrand()
    }

    /** Bot name + the bot's own Telegram photo in the top bar. */
    private fun applyBrand() {
        val name = when {
            config.botName.isNotBlank() -> config.botName
            config.botUsername.isNotBlank() -> "@" + config.botUsername
            else -> getString(R.string.app_name)
        }
        brandName.text = name

        // Server proxy keeps the bot token secret; `fresh=1` bypasses the
        // proxy's file cache so a logo changed in BotFather shows up quickly.
        val botLogo = PortalConfig.PORTAL_URL.trimEnd('/') + PortalConfig.AVATAR_PATH +
            "?bot=1&fresh=1&v=" + Images.cacheStamp()
        Images.loadCircle(
            botLogo,
            brandAvatar,
            R.mipmap.ic_launcher_dark_round,
            config.botPhoto.takeIf { it.isNotBlank() }
        )
    }

    // ---------------------------------------------------------------------
    // Loading
    // ---------------------------------------------------------------------

    override fun refreshAll() {
        refreshState(silent = false)
    }

    /**
     * Fetches `state`, retries transient network failures and stores a snapshot
     * so a signed-in user always sees their last known data, even when the
     * first request fails or the app is reopened offline.
     */
    private fun refreshState(silent: Boolean, attempt: Int = 0) {
        if (attempt == 0) {
            if (stateInFlight) return
            lastRefreshStartMs = System.currentTimeMillis()
            if (!silent && !loadedOnce && !hasCachedState) showSkeleton()
        }
        stateInFlight = true

        // `state` already carries user + config + active + events, so a single
        // round-trip replaces the old me->state pair (roughly twice as fast).
        // `cat_v` tells the bridge which catalog revision we already hold; when
        // it matches, the `services` array is omitted from the reply.
        val knownCatV = getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE)
            .getInt("cat_v", 0)
        BotApi.state(knownCatV, 0) { stateData, stateErr ->
            stateInFlight = false

            if (stateData != null) {
                applyState(stateData)
                offlineOverlay.visibility = View.GONE
                hideSkeleton()
                notifyScreens()
                if (services.isEmpty()) {
                    loadCatalog()
                } else if (!stateData.has("lb") && board.rows.isEmpty()) {
                    // Older bridge without the bundled leaderboard: fetch it
                    // once in the background so the tab still works.
                    loadBoard(board.mode)
                }
                return@state
            }

            // The token was revoked/expired server-side: go back to sign-in
            // instead of showing an empty shell forever.
            if (!BotSession.isSignedIn()) {
                hideSkeleton()
                Ui.toast(this, "Session expired — sign in again")
                startActivity(android.content.Intent(this, LoginActivity::class.java))
                finish()
                return@state
            }

            if (attempt < 2 && isTransient(stateErr)) {
                pollHandler.postDelayed(
                    { refreshState(silent, attempt + 1) },
                    1100L * (attempt + 1)
                )
                return@state
            }

            setConnected(false)
            if (!loadedOnce && !hasCachedState) {
                offlineOverlay.visibility = View.VISIBLE
            } else if (!silent && stateErr != null) {
                Ui.toast(this, stateErr)
            }
            hideSkeleton()
            notifyScreens()
        }
    }

    /** Applies one successful `state` response to the cached models + UI. */
    private fun applyState(stateData: JSONObject) {
        val catV = stateData.optInt("cat_v", 0)
        stateData.optJSONArray("services")?.let { arr ->
            services = arr.objects().map { Service.parse(it) }
            reconcileSelection()
            try {
                File(filesDir, CATALOG_CACHE).writeText(arr.toString())
            } catch (_: Throwable) {
                // Caching is an optimisation only.
            }
        }
        stateData.optJSONObject("user")?.let { user = User.parse(it) }
        stateData.optJSONObject("config")?.let { config = AppConfig.parse(it) }
        active = stateData.optJSONArray("active")?.objects()?.map { ActiveNumber.parse(it) }
            ?: emptyList()
        events = stateData.optJSONArray("events")?.objects()?.map { OtpEvent.parse(it) }
            ?: emptyList()
        stateData.optJSONObject("lb")?.let { board = LeaderBoard.parse(it) }
        loadedOnce = true
        setConnected(true)
        getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE).edit()
            .putInt("cat_v", catV).apply()
        cacheState(stateData)
    }

    /** Writes the user/config/numbers/events snapshot used by [restoreCachedState]. */
    private fun cacheState(stateData: JSONObject) {
        try {
            val snap = JSONObject()
            stateData.optJSONObject("user")?.let { snap.put("user", it) }
            stateData.optJSONObject("config")?.let { snap.put("config", it) }
            stateData.optJSONArray("active")?.let { snap.put("active", it) }
            stateData.optJSONObject("lb")?.let { snap.put("lb", it) }
            stateData.optJSONArray("events")?.let { arr ->
                val cutoff = System.currentTimeMillis() / 1000.0 - 86_400.0
                val keep = org.json.JSONArray()
                for (i in 0 until arr.length()) {
                    val ev = arr.optJSONObject(i) ?: continue
                    val raw = ev.optDouble("ts", 0.0)
                    val ts = if (raw > 100_000_000_000.0) raw / 1000.0 else raw
                    if (ts > 0.0 && ts >= cutoff) keep.put(ev)
                }
                snap.put("events", keep)
            }
            File(filesDir, STATE_CACHE).writeText(snap.toString())
        } catch (_: Throwable) {
            // A failed cache write must never break the live UI.
        }
    }

    /**
     * Restores the last service catalog from disk. Without this a cold start
     * would ask for the catalog again right after `state` (the bridge omits it
     * when `cat_v` already matches), adding a second sequential round-trip to
     * the first screen — the exact delay this release removes.
     */
    private fun restoreCachedCatalog() {
        try {
            val file = File(filesDir, CATALOG_CACHE)
            if (!file.exists()) return
            val arr = org.json.JSONArray(file.readText())
            if (arr.length() == 0) return
            services = arr.objects().map { Service.parse(it) }
            reconcileSelection()
        } catch (_: Throwable) {
            // Corrupt/old catalog: the next `state` reply replaces it.
        }
    }

    /** Paints the last snapshot immediately on launch, before the network call. */
    private fun restoreCachedState() {
        try {
            val file = File(filesDir, STATE_CACHE)
            if (!file.exists()) return
            val snap = JSONObject(file.readText())
            snap.optJSONObject("user")?.let { user = User.parse(it) }
            snap.optJSONObject("config")?.let { config = AppConfig.parse(it) }
            snap.optJSONArray("active")?.let {
                active = it.objects().map { o -> ActiveNumber.parse(o) }
            }
            snap.optJSONArray("events")?.let {
                events = it.objects().map { o -> OtpEvent.parse(o) }
            }
            snap.optJSONObject("lb")?.let { board = LeaderBoard.parse(it) }
            hasCachedState = true
            notifyScreens()
        } catch (_: Throwable) {
            // Corrupt/old cache: ignore it and fall back to the network.
        }
    }

    private fun isTransient(error: String?): Boolean {
        val e = error?.lowercase().orEmpty()
        return e.contains("timeout") || e.contains("timed out") ||
            e.contains("unable to resolve") || e.contains("connect") ||
            e.contains("network") || e.contains("socket") ||
            e.contains("empty response") || e.contains("http 5") ||
            e.contains("broken pipe") || e.contains("reset")
    }

    private fun loadCatalog() {
        BotApi.catalog { data, _ ->
            if (data != null) {
                services = data.optJSONArray("services")?.objects()?.map { Service.parse(it) }
                    ?: emptyList()
                reconcileSelection()
                notifyScreens()
            }
            loadBoard(board.mode)
        }
    }

    override fun loadLeaderboard(mode: String, cb: (LeaderBoard?) -> Unit) {
        BotApi.leaderboard(mode) { data, err ->
            if (data != null) {
                board = LeaderBoard.parse(data)
            } else if (err != null && !isTransient(err)) {
                // A slow/failed hop is already shown inline by the board; only
                // surface real errors so tab switches do not toast on timeouts.
                Ui.toast(this, err)
            }
            cb(if (data != null) board else null)
        }
    }

    private fun loadBoard(mode: String) {
        BotApi.leaderboard(mode) { data, _ ->
            if (data != null) {
                board = LeaderBoard.parse(data)
                leaderboard.onBoard(board)
            }
        }
    }

    private fun reconcileSelection() {
        if (selectedService == null || services.none { it.key == selectedService!!.key }) {
            selectedService = services.firstOrNull()
        }
        val svc = selectedService
        if (svc != null) {
            if (selectedCountry == null || svc.countries.none { it.key == selectedCountry!!.key }) {
                selectedCountry = svc.countries.firstOrNull()
            }
        }
    }

    private fun notifyScreens() {
        if (::getNumber.isInitialized) getNumber.refresh()
        if (::history.isInitialized) history.refresh()
        if (::payment.isInitialized) payment.refresh()
        if (::leaderboard.isInitialized) leaderboard.refresh()
        if (::settings.isInitialized) settings.refresh()
        if (::profile.isInitialized) profile.refresh()
        if (::automation.isInitialized) automation.refresh()
        if (::drawerName.isInitialized) populateDrawer()
    }

    // ---------------------------------------------------------------------
    // ShellHost (data + actions exposed to the screens)
    // ---------------------------------------------------------------------

    override fun user(): User = user
    override fun config(): AppConfig = config
    override fun active(): List<ActiveNumber> = active
    override fun events(): List<OtpEvent> = events
    override fun services(): List<Service> = services
    override fun board(): LeaderBoard = board
    override fun symbol(): String = user.symbol.ifBlank { "$" }
    override fun context(): Context = this
    override fun selectedService(): Service? = selectedService
    override fun selectedCountry(): Country? = selectedCountry
    override fun toast(message: String) = Ui.toast(this, message)
    override fun onChangeTheme() = toggleTheme()

    override fun setSelectedService(service: Service) {
        selectedService = service
        selectedCountry = service.countries.firstOrNull()
        getNumber.refresh()
    }

    override fun setSelectedCountry(country: Country) {
        selectedCountry = country
        getNumber.refresh()
    }

    override fun assign(country: Country, prefix: String, qty: Int, cb: (Boolean, String) -> Unit) {
        // The bridge allocates exactly `qty` numbers in one call (replacing the
        // previous session), so the quantity stepper maps 1:1 to active numbers.
        //
        // `service` must be the catalog slug key (Service.key), e.g.
        // "whatsapp" — NOT the display name ("WhatsApp"); the bridge matches
        // it against the catalog keys.
        val serviceKey = selectedService?.key ?: ""
        if (serviceKey.isBlank()) {
            cb(false, "Pick a service first")
            return
        }
        BotApi.assign(serviceKey, country.key, prefix, qty.coerceIn(1, 50)) { data, err ->
            if (err != null) {
                refreshAll()
                cb(false, err)
            } else {
                applyServerNumbers(data)
                cb(true, "")
            }
        }
    }

    override fun changePortfolio(prefix: String, cb: (Boolean, String) -> Unit) {
        BotApi.change(prefix) { data, err ->
            if (err == null) applyServerNumbers(data) else refreshAll()
            cb(err == null, err ?: "")
        }
    }

    override fun releaseNumber(number: String, cb: () -> Unit) {
        BotApi.release(number) { data, err ->
            if (err != null) {
                Ui.toast(this, err)
                refreshAll()
            } else {
                applyServerNumbers(data)
            }
            cb()
        }
    }

    /**
     * Applies an assign/change/release reply immediately: the bridge already
     * returns the fresh number list and user, so the UI updates without a
     * second state round-trip.
     */
    private fun applyServerNumbers(data: JSONObject?) {
        if (data == null) {
            refreshAll()
            return
        }
        data.optJSONArray("numbers")?.let { arr ->
            active = arr.objects().map { ActiveNumber.parse(it) }
        }
        data.optJSONObject("user")?.let { user = User.parse(it) }
        notifyScreens()
    }

    override fun loadWithdrawals(cb: (List<Withdrawal>) -> Unit) {
        BotApi.withdrawals { data, err ->
            if (data != null) {
                val list = data.optJSONArray("items")?.objects()?.map { Withdrawal.parse(it) }
                    ?: emptyList()
                cb(list)
            } else {
                if (err != null) Ui.toast(this, err)
                cb(emptyList())
            }
        }
    }

    override fun openBot() {
        val u = config.botUsername
        if (u.isNotBlank()) Ui.openUrl(this, "https://t.me/$u")
        else Ui.openUrl(this, PortalConfig.PORTAL_URL)
    }

    override fun enableKeepAlive() {
        try {
            PortalKeepAliveService.start(
                this,
                config.botName.ifBlank {
                    config.botUsername.ifBlank { getString(R.string.app_name) }
                }
            )
            Ui.toast(this, getString(R.string.profile_keepalive_on))
        } catch (t: Throwable) {
            Ui.toast(this, "Could not start background keep-alive")
        }
    }

    override fun exportHistoryCsv() {
        try {
            val rows = StringBuilder()
            rows.append("number,service,country,code,message,time\n")
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            val nowSec = System.currentTimeMillis() / 1000.0
            val removeCc = getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE)
                .getBoolean("history_remove_cc", false)
            for (e in events) {
                // Only the rolling 24h window is saved, matching the History UI.
                if (e.ts <= 0.0 || nowSec - e.ts > 86_400) continue
                rows.append(csv(CountryCodes.format(e.number, e.countryCode, removeCc))).append(',')
                    .append(csv(e.service)).append(',')
                    .append(csv(e.country)).append(',')
                    .append(csv(e.otp)).append(',')
                    .append(csv(e.message)).append(',')
                    .append(fmt.format(Date((e.ts * 1000).toLong()))).append('\n')
            }
            val b64 = Base64.encodeToString(rows.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val name = "otphub-history-24h-${System.currentTimeMillis()}.csv"
            val ok = FileExporter.saveBase64File(this, name, "text/csv", b64)
            Ui.toast(this, if (ok) "Saved $name to Downloads" else "Could not export")
        } catch (t: Throwable) {
            Ui.toast(this, "Could not export")
        }
    }

    private fun csv(v: String): String {
        val s = v.replace("\"", "\"\"")
        return if (s.contains(',') || s.contains('\n') || s.contains('"')) "\"$s\"" else s
    }

    override fun signOut() {
        ConfirmDialog.show(
            this,
            title = "Sign out?",
            message = "You will need your app key from the bot to sign in again.",
            confirmLabel = "Sign out",
            iconRes = R.drawable.ic_logout,
            danger = true
        ) {
            if (AutomationState.running) RidaAutomationService.stop(this)
            CaptchaAlert.stop()
            BotSession.clear()
            startActivity(android.content.Intent(this, LoginActivity::class.java))
            finish()
        }
    }

    // ---------------------------------------------------------------------
    // ---------------------------------------------------------------------
    // Service / country pickers (bottom-sheet modals with search)
    // ---------------------------------------------------------------------

    /** Sizes and shows [dialog] as a bottom sheet covering most of the screen. */
    private fun showSheet(dialog: Dialog) {
        val h = (resources.displayMetrics.heightPixels * 0.82).toInt()
        dialog.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, h)
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0.6f)
        }
        dialog.show()
    }

    override fun pickService() {
        val all = services
        if (all.isEmpty()) {
            Ui.toast(this, "Catalog not loaded yet")
            return
        }

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_service_select)

        val searchEt = dialog.findViewById<EditText>(R.id.svc_search)
        val grid = dialog.findViewById<GridView>(R.id.svc_grid)
        val closeBtn = dialog.findViewById<ImageButton>(R.id.svc_close)

        var shown = all
        grid.adapter = ServiceAdapter(this, shown, selectedService?.key.orEmpty())

        searchEt.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {}
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                val q = s.toString().trim().lowercase()
                shown = if (q.isEmpty()) all else all.filter {
                    it.name.lowercase().contains(q) || it.key.lowercase().contains(q)
                }
                grid.adapter = ServiceAdapter(this@MainActivity, shown, selectedService?.key.orEmpty())
            }
        })

        grid.onItemClickListener = android.widget.AdapterView.OnItemClickListener { _, _, position, _ ->
            shown.getOrNull(position)?.let { setSelectedService(it) }
            dialog.dismiss()
        }
        closeBtn.setOnClickListener { dialog.dismiss() }
        showSheet(dialog)
    }

    override fun pickCountry() {
        val svc = selectedService
        val all = svc?.countries.orEmpty()
        if (all.isEmpty()) {
            Ui.toast(this, "No countries for this service")
            return
        }

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_country_select)

        val searchEt = dialog.findViewById<EditText>(R.id.cty_search)
        val list = dialog.findViewById<ListView>(R.id.cty_list)
        val closeBtn = dialog.findViewById<ImageButton>(R.id.cty_close)

        var shown = all
        list.adapter = CountryAdapter(this, shown, symbol())

        searchEt.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {}
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                val q = s.toString().trim().lowercase()
                shown = if (q.isEmpty()) all else all.filter {
                    it.name.lowercase().contains(q) ||
                        it.code.lowercase().contains(q) ||
                        ("+" + it.code).contains(q)
                }
                list.adapter = CountryAdapter(this@MainActivity, shown, symbol())
            }
        })

        list.onItemClickListener = android.widget.AdapterView.OnItemClickListener { _, _, position, _ ->
            shown.getOrNull(position)?.let { setSelectedCountry(it) }
            dialog.dismiss()
        }
        closeBtn.setOnClickListener { dialog.dismiss() }
        showSheet(dialog)
    }

    /** Service grid cell: real brand icon when known, else a coloured letter badge. */
    private class ServiceAdapter(
        private val ctx: Context,
        private val items: List<Service>,
        private val selectedKey: String
    ) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: Ui.inflate(ctx, R.layout.item_service, parent)
            val svc = items[position]
            val tileV = v.findViewById<View>(R.id.svc_tile)
            val iconV = v.findViewById<ImageView>(R.id.svc_icon)
            val letterV = v.findViewById<TextView>(R.id.svc_letter)
            val res = Ui.brandIcon(svc.key, svc.name)
            if (res != null) {
                tileV.visibility = View.GONE
                iconV.visibility = View.VISIBLE
                letterV.visibility = View.GONE
                iconV.setImageResource(res)
            } else {
                tileV.visibility = View.GONE
                iconV.visibility = View.GONE
                letterV.visibility = View.VISIBLE
                letterV.text = svc.name.trim().take(1).uppercase().ifBlank { "?" }
                letterV.setBackgroundResource(R.drawable.bg_service_badge)
                val c = Ui.color(svc.color, Color.parseColor("#F2743F"))
                letterV.backgroundTintList = ColorStateList.valueOf(c)
                letterV.setTextColor(Color.parseColor("#101418"))
            }
            v.findViewById<TextView>(R.id.svc_name).text = svc.name
            v.setBackgroundResource(
                if (svc.key == selectedKey) R.drawable.bg_service_card_sel
                else R.drawable.bg_service_card
            )
            return v
        }
    }

    /** Country row: flag, name, dial code + availability, price per OTP. */
    private class CountryAdapter(
        private val ctx: Context,
        private val items: List<Country>,
        private val symbol: String
    ) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: Ui.inflate(ctx, R.layout.item_country, parent)
            val c = items[position]
            v.findViewById<TextView>(R.id.cty_flag).text = c.flag.ifBlank { "🌍" }
            v.findViewById<TextView>(R.id.cty_name).text = c.name
            v.findViewById<TextView>(R.id.cty_info).text = "+${c.code}  ·  ${c.count} avail."
            v.findViewById<TextView>(R.id.cty_price).text = "+" + Ui.money(symbol, c.price, 3)
            return v
        }
    }

    override fun pickPrefix(current: String, onSet: (String) -> Unit) {
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.hint = "e.g. 995"
        input.setText(current)
        val pad = Ui.dp(this, 20)
        val wrap = LinearLayout(this)
        wrap.setPadding(pad, pad / 2, pad, 0)
        wrap.addView(input, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        AlertDialog.Builder(this)
            .setTitle("Number prefix")
            .setView(wrap)
            .setNegativeButton("Clear") { _, _ -> onSet("") }
            .setPositiveButton("Set") { _, _ -> onSet(input.text.toString().trim()) }
            .show()
    }

    // ---------------------------------------------------------------------
    // Theme
    // ---------------------------------------------------------------------

    private fun toggleTheme() {
        val next = if (appTheme == PortalConfig.THEME_LIGHT) PortalConfig.THEME_DARK else PortalConfig.THEME_LIGHT
        applyTheme(next)
    }

    override fun setTheme(theme: String) {
        applyTheme(theme)
    }

    private fun applyTheme(theme: String) {
        val light = theme.equals(PortalConfig.THEME_LIGHT, ignoreCase = true)
        appTheme = if (light) PortalConfig.THEME_LIGHT else PortalConfig.THEME_DARK
        themeSwapPending = true

        getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE).edit()
            .putString(PortalConfig.KEY_APP_THEME, appTheme).apply()

        val bg = Color.parseColor(if (light) "#EAE0D2" else "#0F0F13")
        val text = Color.parseColor(if (light) "#1F1A17" else "#F7F1EA")

        window.statusBarColor = bg
        window.navigationBarColor = bg
        findViewById<View>(R.id.root_container).setBackgroundColor(bg)
        findViewById<View>(R.id.topbar).setBackgroundColor(bg)
        findViewById<View>(R.id.bottom_nav).setBackgroundColor(bg)
        offlineOverlay.setBackgroundColor(bg)
        brandName.setTextColor(text)

        val iconTint = ColorStateList.valueOf(text)
        listOf(
            findViewById<ImageView>(R.id.btn_menu),
            findViewById<ImageView>(R.id.btn_refresh),
            findViewById<ImageView>(R.id.btn_theme),
        ).forEach { it.imageTintList = iconTint }

        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
        paintNav()
        notifyScreens()
    }

    // ---------------------------------------------------------------------
    // Connectivity indicator
    // ---------------------------------------------------------------------

    private fun setConnected(on: Boolean) {
        connDot.setBackgroundResource(if (on) R.drawable.bg_dot_live else R.drawable.bg_dot_off)
        connText.text = getString(if (on) R.string.conn_live else R.string.conn_offline)
        connText.setTextColor(Color.parseColor(if (on) "#4CC38A" else "#A6988D"))

        // Animated "Live" badge: a breathing dot, a soft radar halo behind it
        // and a gently pulsing label. Restarted only on a real state change so
        // the 30s poll never makes the badge flicker.
        if (on) {
            if (!livePulseOn) {
                livePulseOn = true
                startLivePulse()
            }
        } else if (livePulseOn || connHalo.visibility == View.VISIBLE) {
            livePulseOn = false
            stopLivePulse()
        }
    }

    /** Starts the breathing dot, halo and label of the "Live" badge. */
    private fun startLivePulse() {
        connHalo.visibility = View.VISIBLE
        Pulse.halo(connHalo)
        Pulse.breathe(connDot, minAlpha = 0.62f, period = 1000L)
        Pulse.breathe(connText, minAlpha = 0.72f, period = 1400L)
    }

    /** Cancels the badge animators; [livePulseOn] keeps the connection state. */
    private fun stopLivePulse() {
        Pulse.stop(connDot)
        Pulse.stop(connText)
        Pulse.stop(connHalo)
        connHalo.visibility = View.INVISIBLE
    }

    // ---------------------------------------------------------------------
    // Launcher alias (theme-matched icon)
    // ---------------------------------------------------------------------

    /**
     * Persists the theme-matched launcher icon. Toggling activity-alias state
     * kills the app's task on some launchers, so this only runs from [onStop]
     * (mirrors the original app, which swapped in `onStop`).
     */
    override fun onStop() {
        super.onStop()
        if (themeSwapPending) {
            themeSwapPending = false
            swapLauncherAlias(appTheme == PortalConfig.THEME_LIGHT)
        }
    }

    override fun onResume() {
        super.onResume()
        // Re-apply the user's avatar whenever the app comes back to the
        // foreground so a newly changed Telegram photo shows up.
        if (::brandAvatar.isInitialized) applyBrand()

        // Keep the account data fresh while the app is visible: an immediate
        // refresh when it has been a while, then a quiet 30s poll.
        if (loadedOnce || hasCachedState) {
            if (System.currentTimeMillis() - lastRefreshStartMs > 20_000L) {
                refreshState(silent = true)
            }
            pollHandler.removeCallbacks(pollTask)
            pollHandler.postDelayed(pollTask, pollDelay())
        }
        // Animators are cancelled in onPause to save battery; resume them.
        if (livePulseOn) startLivePulse()
    }

    override fun onPause() {
        super.onPause()
        pollHandler.removeCallbacks(pollTask)
        stopLivePulse()
    }

    private fun swapLauncherAlias(light: Boolean) {
        try {
            val pm = packageManager
            val dark = ComponentName(packageName, PortalConfig.ALIAS_DARK)
            val bright = ComponentName(packageName, PortalConfig.ALIAS_LIGHT)
            val enable = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            val disable = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            // No-op when the requested alias is already the enabled one.
            val darkOn = pm.getComponentEnabledSetting(dark) == enable
            val lightOn = pm.getComponentEnabledSetting(bright) == enable
            if (light && !lightOn) {
                pm.setComponentEnabledSetting(bright, enable, PackageManager.DONT_KILL_APP)
                pm.setComponentEnabledSetting(dark, disable, PackageManager.DONT_KILL_APP)
            } else if (!light && !darkOn) {
                pm.setComponentEnabledSetting(dark, enable, PackageManager.DONT_KILL_APP)
                pm.setComponentEnabledSetting(bright, disable, PackageManager.DONT_KILL_APP)
            }
        } catch (_: Throwable) {
            // Some launchers/ROMs refuse the change; the icon simply stays.
        }
    }

    // ---------------------------------------------------------------------
    // Misc
    // ---------------------------------------------------------------------

    companion object {
        const val TAB_NUMBER = 0
        const val TAB_HISTORY = 1
        const val TAB_PAYMENT = 2
        const val TAB_LEADERBOARD = 3
        private const val TAB_SETTINGS = 4
        private const val STATE_CACHE = "state_cache.json"
        private const val CATALOG_CACHE = "catalog_cache.json"
    }
}
