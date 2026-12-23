package com.amir.otphub.screens

import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import com.amir.otphub.AutomationState
import com.amir.otphub.BotApi
import com.amir.otphub.BotSession
import com.amir.otphub.Country
import com.amir.otphub.CountryCodes
import com.amir.otphub.OtpHubAccessibilityService
import com.amir.otphub.R
import com.amir.otphub.RidaAutomationService
import com.amir.otphub.RidaConfig
import com.amir.otphub.Service
import com.amir.otphub.ShellHost
import com.amir.otphub.Ui
import com.amir.otphub.buildFullNumber
import org.json.JSONObject

/**
 * "Automation" screen reached from the sidebar drawer.
 *
 * Shows the Rida app card and lets the user pick (or type) the OTP HUB bot
 * service/group and country, or enter a number prefix, then starts the
 * non-stop [RidaAutomationService] that pulls numbers from the bot session and
 * automates the Rida app.
 */
class AutomationScreen(private val shell: ShellHost) {

    private val ctx: Context = shell.context()
    val view: View = Ui.inflate(ctx, R.layout.fragment_automation, null)

    private val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())

    private val headerBack: TextView = view.findViewById(R.id.auto_header_back)
    private val headerPill: TextView = view.findViewById(R.id.auto_header_pill)
    private val appsPage: View = view.findViewById(R.id.auto_page_apps)
    private val detailPage: View = view.findViewById(R.id.auto_page_detail)
    private val appRidaCard: View = view.findViewById(R.id.auto_app_rida)
    private val appRidaHint: TextView = view.findViewById(R.id.auto_app_rida_hint)
    private val appRidaBadge: TextView = view.findViewById(R.id.auto_app_rida_badge)
    private val ridaCard: View = view.findViewById(R.id.auto_rida_card)
    private val ridaHint: TextView = view.findViewById(R.id.auto_rida_hint)
    private val ridaBadge: TextView = view.findViewById(R.id.auto_rida_badge)

    private val serviceEt: EditText = view.findViewById(R.id.auto_service_input)
    private val pickServiceBtn: TextView = view.findViewById(R.id.auto_pick_service)
    private val countryRow: View = view.findViewById(R.id.auto_country_row)
    private val countryFlag: TextView = view.findViewById(R.id.auto_country_flag)
    private val countryTv: TextView = view.findViewById(R.id.auto_country)
    private val countryKeyEt: EditText = view.findViewById(R.id.auto_country_key_input)
    private val isoEt: EditText = view.findViewById(R.id.auto_iso_input)
    private val dialEt: EditText = view.findViewById(R.id.auto_dial_input)
    private val prefixEt: EditText = view.findViewById(R.id.auto_prefix_input)
    private val flightCb: CheckBox = view.findViewById(R.id.auto_opt_flight)
    private val alarmCb: CheckBox = view.findViewById(R.id.auto_opt_alarm)

    private val accDot: TextView = view.findViewById(R.id.auto_acc_dot)
    private val accStatus: TextView = view.findViewById(R.id.auto_acc_status)
    private val accBtn: TextView = view.findViewById(R.id.auto_acc_btn)

    private val toggle: View = view.findViewById(R.id.auto_toggle)
    private val toggleLabel: TextView = view.findViewById(R.id.auto_toggle_label)

    private val stageTv: TextView = view.findViewById(R.id.auto_status_stage)
    private val numberTv: TextView = view.findViewById(R.id.auto_status_number)
    private val metaTv: TextView = view.findViewById(R.id.auto_status_meta)
    private val statNumbers: TextView = view.findViewById(R.id.auto_stat_numbers)
    private val statOtps: TextView = view.findViewById(R.id.auto_stat_otps)
    private val statFails: TextView = view.findViewById(R.id.auto_stat_fails)
    private val logScroll: ScrollView = view.findViewById(R.id.auto_log_scroll)
    private val logTv: TextView = view.findViewById(R.id.auto_log)

    private var catalog: List<Service> = shell.services()
    private var catalogLoading = false
    private var pickedKey = ""
    private var pickedName = ""
    private var lastLogVersion = -1L
    private var showingDetail = false

    private val ticker = object : Runnable {
        override fun run() {
            refreshLive()
            if (view.isAttachedToWindow) handler.postDelayed(this, 500L)
        }
    }

    init {
        // Restore persisted setup before attaching watchers so loading does
        // not trigger a save/refresh storm.
        serviceEt.setText(prefs.getString(K_SERVICE, ""))
        countryKeyEt.setText(prefs.getString(K_COUNTRY_KEY, ""))
        isoEt.setText(prefs.getString(K_ISO, ""))
        dialEt.setText(prefs.getString(K_DIAL, ""))
        prefixEt.setText(prefs.getString(K_PREFIX, ""))
        pickedKey = prefs.getString(K_PICKED_KEY, "") ?: ""
        pickedName = prefs.getString(K_PICKED_NAME, "") ?: ""
        flightCb.isChecked = prefs.getBoolean(K_FLIGHT, true)
        alarmCb.isChecked = prefs.getBoolean(K_ALARM, true)

        pickServiceBtn.setOnClickListener { openServicePicker() }
        countryRow.setOnClickListener { openCountryPicker() }
        appRidaCard.setOnClickListener {
            showingDetail = true
            refreshUi()
        }
        headerBack.setOnClickListener {
            showingDetail = false
            refreshUi()
        }
        ridaCard.setOnClickListener { openCountryPicker() }
        accBtn.setOnClickListener { openAccessibilitySettings() }
        toggle.setOnClickListener { onToggle() }

        serviceEt.addTextChangedListener(textWatcher { savePrefs(); refreshUi() })
        prefixEt.addTextChangedListener(textWatcher { savePrefs(); refreshUi() })
        countryKeyEt.addTextChangedListener(textWatcher { savePrefs(); refreshUi() })
        dialEt.addTextChangedListener(textWatcher { savePrefs(); refreshUi() })
        isoEt.addTextChangedListener(textWatcher {
            val iso = isoEt.text.toString().trim().uppercase()
            val d = CountryCodes.dial(iso)
            if (iso.length == 2 && d.isNotEmpty() && onlyDigits(dialEt.text.toString()) != d) {
                dialEt.setText(d)
            }
            savePrefs()
            refreshUi()
        })
        flightCb.setOnCheckedChangeListener { _, _ -> savePrefs() }
        alarmCb.setOnCheckedChangeListener { _, _ -> savePrefs() }

        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                handler.removeCallbacks(ticker)
                handler.post(ticker)
            }

            override fun onViewDetachedFromWindow(v: View) {
                handler.removeCallbacks(ticker)
            }
        })
    }

    // ---------------------------------------------------------------------
    // Public refresh (called by MainActivity when the screen is shown)
    // ---------------------------------------------------------------------

    fun refresh() {
        ensureCatalog()
        refreshUi()
        if (view.isAttachedToWindow) {
            handler.removeCallbacks(ticker)
            handler.post(ticker)
        }
    }

    /** Called when Automation is opened from the drawer: always start at the apps list. */
    fun openAppsList() {
        showingDetail = false
        refreshUi()
    }

    // ---------------------------------------------------------------------
    // Persistence
    // ---------------------------------------------------------------------

    private fun savePrefs() {
        prefs.edit()
            .putString(K_SERVICE, serviceEt.text.toString().trim())
            .putString(K_COUNTRY_KEY, countryKeyEt.text.toString().trim())
            .putString(K_ISO, isoEt.text.toString().trim().uppercase())
            .putString(K_DIAL, onlyDigits(dialEt.text.toString()))
            .putString(K_PREFIX, onlyDigits(prefixEt.text.toString()).take(10))
            .putString(K_PICKED_KEY, pickedKey)
            .putString(K_PICKED_NAME, pickedName)
            .putBoolean(K_FLIGHT, flightCb.isChecked)
            .putBoolean(K_ALARM, alarmCb.isChecked)
            .apply()
    }

    // ---------------------------------------------------------------------
    // Catalog
    // ---------------------------------------------------------------------

    private fun ensureCatalog() {
        val fresh = shell.services()
        if (fresh.isNotEmpty()) catalog = fresh
        if (catalog.isNotEmpty() || catalogLoading) return
        catalogLoading = true
        BotApi.call("catalog", JSONObject()) { data, _ ->
            catalogLoading = false
            if (data != null) {
                val arr = data.optJSONArray("services")
                val list = ArrayList<Service>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { list.add(Service.parse(it)) }
                    }
                }
                if (list.isNotEmpty()) catalog = list
            }
            handler.post { refreshUi() }
        }
    }

    private fun matchService(): Service? {
        val key = serviceEt.text.toString().trim()
        if (key.isEmpty()) return null
        return catalog.firstOrNull {
            it.key.equals(key, ignoreCase = true) || it.name.equals(key, ignoreCase = true)
        }
    }

    // ---------------------------------------------------------------------
    // Setup UI
    // ---------------------------------------------------------------------

    private fun refreshUi() {
        val svc = matchService()
        val key = serviceEt.text.toString().trim()
        val iso = isoEt.text.toString().trim().uppercase()
        val dial = onlyDigits(dialEt.text.toString())
        val ckey = countryKeyEt.text.toString().trim()
        val prefix = onlyDigits(prefixEt.text.toString())

        countryFlag.text = CountryCodes.flag(iso)
        val label = when {
            ckey.isNotEmpty() && ckey == pickedKey && pickedName.isNotBlank() -> pickedName
            ckey.isNotEmpty() -> ckey
            else -> "Country chunein ya manual likhein"
        }
        countryTv.text =
            if (ckey.isNotEmpty() && dial.isNotEmpty()) "$label · +$dial" else label

        pickServiceBtn.text = if (svc != null) {
            "Stock service: ${svc.name} (${svc.countries.size} countries)"
        } else {
            "Bot stock se service chunein"
        }

        refreshLive()
    }

    private fun refreshLive() {
        val running = AutomationState.running
        val accOn = isAccessibilityEnabled()
        val key = serviceEt.text.toString().trim()
        val iso = isoEt.text.toString().trim().uppercase()
        val ckey = countryKeyEt.text.toString().trim()
        val dial = onlyDigits(dialEt.text.toString())
        val prefix = onlyDigits(prefixEt.text.toString())

        val installed = isRidaInstalled()
        val label = when {
            ckey.isNotEmpty() && ckey == pickedKey && pickedName.isNotBlank() -> pickedName
            ckey.isNotEmpty() -> ckey
            else -> ""
        }

        appsPage.visibility = if (showingDetail) View.GONE else View.VISIBLE
        detailPage.visibility = if (showingDetail) View.VISIBLE else View.GONE
        headerBack.visibility = if (showingDetail) View.VISIBLE else View.GONE

        ridaHint.text = when {
            !installed -> "Rida app install nahi hai — Play Store se install karein"
            key.isEmpty() -> "Service/group likhein ya stock se chunein"
            ckey.isEmpty() || dial.isEmpty() ->
                "Country chunein ya country key + dial + prefix likhein"
            else -> buildString {
                append(key).append(" · ").append(label).append(" · +").append(dial)
                if (prefix.isNotEmpty()) append(" · prefix ").append(prefix)
            }
        }
        ridaHint.setTextColor(Color.parseColor(if (!installed) "#E5533D" else "#F2743F"))

        accDot.setTextColor(Color.parseColor(if (accOn) "#4CC38A" else "#E5533D"))
        accStatus.text = if (accOn) {
            "ON — Rida automation chal sakti hai"
        } else {
            "OFF — automation ke liye ON karein"
        }
        accBtn.text = if (accOn) "Settings" else "Enable"

        headerPill.text = if (running) "RUNNING" else "IDLE"
        headerPill.setTextColor(Color.parseColor(if (running) "#4CC38A" else "#A6988D"))

        val ready = accOn && key.isNotEmpty() && ckey.isNotEmpty() && dial.isNotEmpty()
        val badgeText = when {
            running -> "RUNNING"
            ready -> "READY"
            else -> "SETUP"
        }
        val badgeColor = Color.parseColor(if (running) "#F2743F" else "#A6988D")
        ridaBadge.text = badgeText
        ridaBadge.setTextColor(badgeColor)
        appRidaBadge.text = badgeText
        appRidaBadge.setTextColor(badgeColor)

        val runDial = onlyDigits(AutomationState.dialCode)
        if (running) {
            val live = buildString {
                if (AutomationState.service.isNotBlank()) append(AutomationState.service)
                if (AutomationState.country.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(AutomationState.country)
                }
                if (runDial.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append("+").append(runDial)
                }
            }
            if (live.isNotEmpty()) {
                ridaHint.text = live
                ridaHint.setTextColor(Color.parseColor("#F2743F"))
                appRidaHint.text = live
                appRidaHint.setTextColor(Color.parseColor("#F2743F"))
            } else {
                appRidaHint.text = "Automation chal rahi hai — tap karein"
                appRidaHint.setTextColor(Color.parseColor("#F2743F"))
            }
        } else {
            appRidaHint.text = when {
                !installed -> "Rida app install nahi hai"
                ready -> "Tap karein setup aur start ke liye"
                else -> "Tap karein setup ke liye"
            }
            appRidaHint.setTextColor(Color.parseColor(if (!installed) "#E5533D" else "#F2743F"))
        }

        if (running) {
            toggle.setBackgroundResource(R.drawable.bg_btn_danger)
            toggleLabel.text = "⏹  Stop Automation"
        } else {
            toggle.setBackgroundResource(R.drawable.bg_btn_orange)
            toggleLabel.text = "▶  Start Automation"
        }

        stageTv.text = AutomationState.stage.ifBlank { "Idle" }

        val raw = AutomationState.currentNumber
        numberTv.text = when {
            raw.isBlank() -> "—"
            runDial.isNotEmpty() -> buildFullNumber(raw, runDial).first
            else -> raw
        }

        val meta = StringBuilder()
        if (AutomationState.service.isNotBlank()) {
            meta.append(AutomationState.service)
            if (AutomationState.country.isNotBlank()) {
                meta.append(" · ").append(AutomationState.country)
            }
            if (runDial.isNotEmpty()) meta.append(" · +").append(runDial)
        }
        if (running && AutomationState.startedAt > 0L) {
            val elapsed = ((System.currentTimeMillis() - AutomationState.startedAt) / 1000L)
                .coerceAtLeast(0L)
            if (meta.isNotEmpty()) meta.append(" · ")
            meta.append("⏱ ").append(Ui.clock(elapsed))
        }
        if (AutomationState.lastError.isNotBlank()) {
            if (meta.isNotEmpty()) meta.append("\n")
            meta.append("⚠ ").append(AutomationState.lastError)
        }
        metaTv.text = meta.toString()
        metaTv.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE

        statNumbers.text = AutomationState.numbersDone.toString()
        statOtps.text = AutomationState.batchesDone.toString()
        statFails.text = AutomationState.failures.toString()

        if (AutomationState.logVersion != lastLogVersion) {
            lastLogVersion = AutomationState.logVersion
            val lines = AutomationState.snapshotLogs()
            logTv.text = if (lines.isEmpty()) "Abhi koi log nahi." else lines.joinToString("\n")
            logTv.setTextColor(
                Color.parseColor(if (lines.isEmpty()) "#A6988D" else "#F7F1EA")
            )
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ---------------------------------------------------------------------
    // Device checks / shortcuts
    // ---------------------------------------------------------------------

    private fun isRidaInstalled(): Boolean = try {
        ctx.packageManager.getLaunchIntentForPackage(RIDA_PKG) != null
    } catch (_: Throwable) {
        false
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (OtpHubAccessibilityService.isConnected()) return true
        return try {
            val enabled = Settings.Secure.getString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""
            val me = ComponentName(ctx, OtpHubAccessibilityService::class.java)
                .flattenToString()
            val short = ComponentName(ctx, OtpHubAccessibilityService::class.java)
                .flattenToShortString()
            enabled.split(':').any {
                it.equals(me, ignoreCase = true) || it.equals(short, ignoreCase = true)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun openAccessibilitySettings() {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            shell.toast("Settings me OTP HUB Automation ON karein")
        } catch (_: Throwable) {
            shell.toast("Accessibility settings nahi khul sakin")
        }
    }

    // ---------------------------------------------------------------------
    // Start / stop
    // ---------------------------------------------------------------------

    private fun onToggle() {
        if (AutomationState.running) {
            RidaAutomationService.stop(ctx)
            shell.toast("Automation stop ho rahi hai…")
            handler.postDelayed({ refreshLive() }, 250)
            return
        }

        val service = serviceEt.text.toString().trim()
        val country = countryKeyEt.text.toString().trim()
        val iso = isoEt.text.toString().trim().uppercase()
        val dial = onlyDigits(dialEt.text.toString())
        val prefix = onlyDigits(prefixEt.text.toString()).take(10)

        if (service.isEmpty()) {
            shell.toast("Service / group name likhein")
            serviceEt.requestFocus()
            return
        }
        if (country.isEmpty()) {
            shell.toast("Country chunein ya country key likhein")
            countryKeyEt.requestFocus()
            openCountryPicker()
            return
        }
        if (dial.isEmpty()) {
            shell.toast("Country dial code likhein (jaise 221)")
            dialEt.requestFocus()
            return
        }
        if (!BotSession.isSignedIn()) {
            shell.toast("Login expired — dobara sign in karein")
            return
        }
        if (!isRidaInstalled()) {
            shell.toast("Rida app install nahi hai")
            return
        }
        if (!isAccessibilityEnabled()) {
            shell.toast("Pehle Accessibility Service ON karein")
            openAccessibilitySettings()
            return
        }
        if (AutomationState.running) return

        if (prefixEt.text.toString() != prefix) prefixEt.setText(prefix)
        savePrefs()
        hideKeyboard()

        val countryName = if (country == pickedKey && pickedName.isNotBlank()) pickedName else country
        val cfg = RidaConfig(
            service = service,
            countryKey = country,
            countryName = countryName,
            countryIso = iso,
            dialDigits = dial,
            prefix = prefix,
            flightEnabled = flightCb.isChecked,
            captchaAlarmEnabled = alarmCb.isChecked
        )
        try {
            RidaAutomationService.start(ctx, cfg)
            handler.postDelayed({ refreshLive() }, 400)
        } catch (t: Throwable) {
            shell.toast("Start fail: ${t.message ?: "unknown error"}")
        }
    }

    private fun hideKeyboard() {
        try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
        } catch (_: Throwable) {
        }
    }

    // ---------------------------------------------------------------------
    // Service picker (OTP HUB bot catalog)
    // ---------------------------------------------------------------------

    private fun openServicePicker() {
        if (catalog.isEmpty()) {
            ensureCatalog()
            shell.toast("Catalog load ho raha hai — thodi der baad tap karein")
            return
        }

        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_service_select)

        val searchEt = dialog.findViewById<EditText>(R.id.svc_search)
        val grid = dialog.findViewById<GridView>(R.id.svc_grid)
        val closeBtn = dialog.findViewById<ImageButton>(R.id.svc_close)

        var shown = catalog
        grid.adapter = ServiceGridAdapter(shown)

        searchEt.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {}
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                val q = s.toString().trim().lowercase()
                shown = if (q.isEmpty()) catalog else catalog.filter {
                    it.name.lowercase().contains(q) || it.key.lowercase().contains(q)
                }
                grid.adapter = ServiceGridAdapter(shown)
            }
        })

        grid.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
            val svc = shown.getOrNull(position)
            if (svc != null) {
                dialog.dismiss()
                serviceEt.setText(svc.key)
                savePrefs()
                refreshUi()
                if (svc.countries.isNotEmpty()) {
                    handler.postDelayed({ openCountryPicker() }, 220)
                } else {
                    shell.toast("Is service ke countries stock me nahi — country key/ISO/dial manually likhein")
                    countryKeyEt.requestFocus()
                }
            }
        }
        closeBtn.setOnClickListener { dialog.dismiss() }
        showSheet(dialog)
    }

    private inner class ServiceGridAdapter(private val items: List<Service>) : BaseAdapter() {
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
            val selected = svc.key.equals(serviceEt.text.toString().trim(), ignoreCase = true)
            v.setBackgroundResource(
                if (selected) R.drawable.bg_service_card_sel else R.drawable.bg_service_card
            )
            return v
        }
    }

    // ---------------------------------------------------------------------
    // Country picker (countries of the selected service in bot stock)
    // ---------------------------------------------------------------------

    private fun openCountryPicker() {
        val serviceKey = serviceEt.text.toString().trim()
        if (serviceKey.isEmpty()) {
            shell.toast("Pehle service/group chunein ya likhein")
            openServicePicker()
            return
        }
        val svc = matchService()
        val all = svc?.countries.orEmpty()
        if (all.isEmpty()) {
            if (catalogLoading) {
                shell.toast("Catalog load ho raha hai — thodi der baad tap karein")
            } else {
                shell.toast("Is service ke liye bot stock me countries nahi mile — country key/ISO/dial ya prefix manually likhein")
                if (countryKeyEt.text.toString().isBlank()) countryKeyEt.requestFocus()
                else prefixEt.requestFocus()
            }
            return
        }

        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_country_select)

        val searchEt = dialog.findViewById<EditText>(R.id.cty_search)
        val list = dialog.findViewById<ListView>(R.id.cty_list)
        val closeBtn = dialog.findViewById<ImageButton>(R.id.cty_close)

        fun compose(query: String): List<Country> {
            val q = query.trim().lowercase()
            val countries = if (q.isEmpty()) all else all.filter {
                it.name.lowercase().contains(q) ||
                    it.code.lowercase().contains(q) ||
                    ("+" + CountryCodes.dial(it.code)).contains(q) ||
                    CountryCodes.dial(it.code).contains(q)
            }
            return if (q.isEmpty()) listOf(MANUAL_COUNTRY) + countries else countries
        }

        var shown = compose("")
        list.adapter = CountryPickAdapter(shown)

        searchEt.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {}
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                shown = compose(s.toString())
                list.adapter = CountryPickAdapter(shown)
            }
        })

        list.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
            val c = shown.getOrNull(position)
            if (c != null) {
                dialog.dismiss()
                if (c.key == MANUAL_COUNTRY.key) {
                    shell.toast("Country key/ISO/dial ya prefix manually likhein")
                    if (countryKeyEt.text.toString().isBlank()) countryKeyEt.requestFocus()
                    else prefixEt.requestFocus()
                } else {
                    applyCountry(c)
                }
            }
        }
        closeBtn.setOnClickListener { dialog.dismiss() }
        showSheet(dialog)
    }

    private fun applyCountry(c: Country) {
        pickedKey = c.key
        pickedName = c.name.ifBlank { c.key }
        countryKeyEt.setText(c.key)
        isoEt.setText(c.code.uppercase())
        val d = CountryCodes.dial(c.code)
        if (d.isNotEmpty()) {
            dialEt.setText(d)
        } else if (c.code.isNotBlank() && c.code.all { it.isDigit() }) {
            dialEt.setText(c.code)
        }
        savePrefs()
        refreshUi()
        if (d.isEmpty()) {
            shell.toast("Dial code auto-detect nahi hua — dial field check/edit karein")
        }
    }

    private inner class CountryPickAdapter(private val items: List<Country>) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: Ui.inflate(ctx, R.layout.item_country, parent)
            val c = items[position]
            val flagTv = v.findViewById<TextView>(R.id.cty_flag)
            val nameTv = v.findViewById<TextView>(R.id.cty_name)
            val infoTv = v.findViewById<TextView>(R.id.cty_info)
            val priceTv = v.findViewById<TextView>(R.id.cty_price)
            val perTv = v.findViewById<TextView>(R.id.cty_per)

            if (c.key == MANUAL_COUNTRY.key) {
                flagTv.text = "✏️"
                nameTv.text = "Manual country ya prefix"
                infoTv.text = "Country key, ISO, dial ya prefix khud likhein"
                priceTv.text = ""
                perTv.text = ""
            } else {
                val dial = CountryCodes.dial(c.code)
                flagTv.text = c.flag.ifBlank { CountryCodes.flag(c.code) }
                nameTv.text = c.name
                infoTv.text = buildString {
                    if (dial.isNotEmpty()) append("+").append(dial).append("  ·  ")
                    append(c.count).append(" avail.")
                }
                priceTv.text = if (c.price > 0.0) "+" + Ui.money(shell.symbol(), c.price, 3) else ""
                perTv.text = if (c.price > 0.0) "per OTP" else ""
            }
            return v
        }
    }

    // ---------------------------------------------------------------------
    // Misc helpers
    // ---------------------------------------------------------------------

    private fun showSheet(dialog: Dialog) {
        val h = (ctx.resources.displayMetrics.heightPixels * 0.82).toInt()
        dialog.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, h)
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0.6f)
        }
        dialog.show()
    }

    private fun textWatcher(after: () -> Unit): TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = after()
    }

    private fun onlyDigits(value: String?): String {
        if (value == null) return ""
        val sb = StringBuilder(value.length)
        for (ch in value) if (ch.isDigit()) sb.append(ch)
        return sb.toString()
    }

    companion object {
        private const val RIDA_PKG = "com.ridataxi.rider"
        private const val PREFS = "smshub_automation"
        private const val K_SERVICE = "service"
        private const val K_COUNTRY_KEY = "country_key"
        private const val K_ISO = "country_iso"
        private const val K_DIAL = "dial"
        private const val K_PREFIX = "prefix"
        private const val K_PICKED_KEY = "picked_key"
        private const val K_PICKED_NAME = "picked_name"
        private const val K_FLIGHT = "flight"
        private const val K_ALARM = "alarm"
        private const val MANUAL_KEY = "__manual__"

        private val MANUAL_COUNTRY = Country(
            key = MANUAL_KEY,
            name = "Manual country ya prefix",
            code = "",
            flag = "✏️"
        )
    }
}
