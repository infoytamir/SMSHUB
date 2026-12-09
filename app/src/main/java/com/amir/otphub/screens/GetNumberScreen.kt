package com.amir.otphub.screens

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.amir.otphub.ActiveNumber
import com.amir.otphub.Country
import com.amir.otphub.CountryCodes
import com.amir.otphub.R
import com.amir.otphub.ShellHost
import com.amir.otphub.Ui

/**
 * "Get Number" home screen: balance + earn card, service/country selectors,
 * quantity stepper, server rate-limit banner and the list of allocated numbers
 * with a live expiry countdown and a depleting progress bar per number.
 */
class GetNumberScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(shell.context(), R.layout.fragment_get_number, null)

    private val balance: TextView = view.findViewById(R.id.gn_balance)
    private val currency: TextView = view.findViewById(R.id.gn_currency)
    private val earn: TextView = view.findViewById(R.id.gn_earn)
    private val earnPill: View = view.findViewById(R.id.gn_earn_pill)

    private val serviceTile: View = view.findViewById(R.id.gn_service_tile)
    private val serviceIcon: ImageView = view.findViewById(R.id.gn_service_icon)
    private val serviceBadgeText: TextView = view.findViewById(R.id.gn_service_badge_text)
    private val serviceTv: TextView = view.findViewById(R.id.gn_service)
    private val serviceSub: TextView = view.findViewById(R.id.gn_service_sub)

    private val countryFlag: TextView = view.findViewById(R.id.gn_country_flag)
    private val countryTv: TextView = view.findViewById(R.id.gn_country)
    private val countrySub: TextView = view.findViewById(R.id.gn_country_sub)

    private val prefixTv: TextView = view.findViewById(R.id.gn_prefix)
    private val qtyValue: TextView = view.findViewById(R.id.gn_qty_value)
    private val qtyMax: TextView = view.findViewById(R.id.gn_qty_max)
    private val getBtn: Button = view.findViewById(R.id.gn_get)
    private val qtyMinus: TextView = view.findViewById(R.id.gn_qty_minus)
    private val qtyPlus: TextView = view.findViewById(R.id.gn_qty_plus)

    private val rateBanner: View = view.findViewById(R.id.gn_ratelimit)
    private val rateText: TextView = view.findViewById(R.id.gn_rl_text)
    private val rateTime: TextView = view.findViewById(R.id.gn_rl_time)

    private val countPill: TextView = view.findViewById(R.id.gn_count_pill)
    private val ccTrack: FrameLayout = view.findViewById(R.id.gn_cc_track)
    private val ccKnob: View = view.findViewById(R.id.gn_cc_knob)
    private val numbersBox: LinearLayout = view.findViewById(R.id.gn_numbers)
    private val empty: TextView = view.findViewById(R.id.gn_empty)

    private var qty = 1
    private var removeCc = false

    /** How long an allocated number stays usable (seconds). */
    private var ttlSec: Long = DEFAULT_TTL_SEC

    /** Millisecond timestamp until which "Get Number" stays disabled. */
    private var cooldownUntil = 0L

    private val prefs by lazy {
        shell.context().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** One live countdown row; updated once per second while the screen is attached. */
    private class RowTimer(
        val time: TextView,
        val bar: ProgressBar,
        val status: TextView,
        val dot: View,
        val assignedAt: Double
    )

    private val rowTimers = mutableListOf<RowTimer>()
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            val nowMs = System.currentTimeMillis()
            val nowSec = nowMs / 1000.0

            for (r in rowTimers) {
                val elapsed = (nowSec - r.assignedAt).coerceAtLeast(0.0)
                val remain = (ttlSec - elapsed).toLong().coerceAtLeast(0L)
                r.time.text = Ui.clock(remain)
                r.bar.progress = ((remain * 100) / ttlSec).toInt().coerceIn(0, 100)
                if (remain <= 0L) {
                    r.status.text = ctx().getString(R.string.gn_expired)
                    r.status.setTextColor(Ui.color("#5C5D66", Color.GRAY))
                    r.dot.setBackgroundResource(R.drawable.bg_dot_off)
                    r.bar.progressTintList = ColorStateList.valueOf(Ui.color("#5C5D66", Color.GRAY))
                }
            }

            if (cooldownUntil > nowMs) {
                val left = ((cooldownUntil - nowMs) / 1000.0).let { Math.ceil(it).toInt() }.coerceAtLeast(1)
                rateBanner.visibility = View.VISIBLE
                rateText.text = ctx().getString(R.string.gn_ratelimit, left)
                rateTime.text = "${left}s"
                getBtn.isEnabled = false
                getBtn.alpha = 0.55f
            } else {
                rateBanner.visibility = View.GONE
                getBtn.isEnabled = true
                getBtn.alpha = 1f
            }

            if (view.isAttachedToWindow) handler.postDelayed(this, 1000)
        }
    }

    init {
        removeCc = prefs.getBoolean(KEY_REMOVE_CC, false)

        view.findViewById<View>(R.id.gn_service_card).setOnClickListener { shell.pickService() }
        view.findViewById<View>(R.id.gn_country_card).setOnClickListener { shell.pickCountry() }
        qtyMinus.setOnClickListener {
            if (qty > 1) {
                qty--
                refreshQuantity()
            }
        }
        qtyPlus.setOnClickListener {
            if (qty < maxQty()) {
                qty++
                refreshQuantity()
            }
        }
        earnPill.setOnClickListener { shell.openBot() }
        getBtn.setOnClickListener { onGetNumber() }
        view.findViewById<View>(R.id.gn_change).setOnClickListener { onChange() }
        view.findViewById<View>(R.id.gn_remove_cc).setOnClickListener { toggleRemoveCc() }
        // Long-press the count pill to release every active number.
        countPill.setOnLongClickListener {
            onRemoveAll()
            true
        }
        // Long-press the Quantity row to set a prefix filter.
        view.findViewById<View>(R.id.gn_prefix).setOnLongClickListener {
            shell.pickPrefix(prefix) { value ->
                prefix = value
                refresh()
            }
            true
        }

        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                handler.removeCallbacks(ticker)
                handler.post(ticker)
            }

            override fun onViewDetachedFromWindow(v: View) {
                handler.removeCallbacks(ticker)
            }
        })

        paintToggle()
    }

    private var prefix = ""

    private fun ctx() = view.context

    private fun maxQty(): Int {
        // The quantity is how many numbers to allocate. Allow up to what is in
        // stock (capped at 50) instead of the old per-request `numReq` limit.
        val stock = shell.selectedCountry()?.count ?: 0
        val cap = if (stock > 0) stock else MAX_QTY
        return cap.coerceIn(1, MAX_QTY)
    }

    fun refresh() {
        val max = maxQty()
        if (qty > max) qty = max

        val user = shell.user()
        balance.text = Ui.money(shell.symbol(), user.balance)
        currency.text = shell.config().currency.ifBlank { "" }
        earn.text = "+" + Ui.money(shell.symbol(), user.earned)
        paintToggle()

        // ---- Service selector (brand logo on a white tile, else letter badge)
        val svc = shell.selectedService()
        val brand = svc?.let { Ui.brandIcon(it.key, it.name) }
        if (svc != null) {
            serviceTv.text = svc.name
            serviceSub.text = ctx().getString(R.string.gn_service)
            if (brand != null) {
                serviceTile.visibility = View.VISIBLE
                serviceIcon.visibility = View.VISIBLE
                serviceBadgeText.visibility = View.GONE
                serviceIcon.setImageResource(brand)
            } else {
                serviceTile.visibility = View.GONE
                serviceIcon.visibility = View.GONE
                serviceBadgeText.visibility = View.VISIBLE
                serviceBadgeText.text = svc.name.trim().take(1).uppercase().ifBlank { "S" }
                serviceBadgeText.backgroundTintList = ColorStateList.valueOf(
                    Ui.color(svc.color, DEFAULT_SERVICE_COLOR)
                )
                serviceBadgeText.setTextColor(Color.parseColor("#101418"))
            }
        } else {
            serviceTv.text = "—"
            serviceSub.text = ctx().getString(R.string.gn_service)
            serviceTile.visibility = View.GONE
            serviceIcon.visibility = View.GONE
            serviceBadgeText.visibility = View.VISIBLE
            serviceBadgeText.text = "S"
            serviceBadgeText.backgroundTintList = ColorStateList.valueOf(DEFAULT_SERVICE_COLOR)
        }

        // ---- Country selector
        val country = shell.selectedCountry()
        countryFlag.text = country?.let { CountryCodes.flag(it.code) } ?: "🌍"
        countryTv.text = country?.name ?: "—"
        countrySub.text = countrySubtitle(country)

        refreshQuantity()
        renderNumbers(shell.active())
    }

    private fun refreshQuantity() {
        prefixTv.text = if (prefix.isBlank()) {
            ctx().getString(R.string.gn_quantity)
        } else {
            ctx().getString(R.string.gn_quantity) + "  ·  " + prefix
        }
        qtyValue.text = "$qty"
        qtyMax.text = "/${maxQty()}"
        getBtn.text = ctx().getString(R.string.gn_get_number_x, qty)
    }

    private fun countrySubtitle(c: Country?): String {
        if (c == null) return ""
        val price = Ui.rate(c.price)
        return if (c.count > 0) "$price  ·  ${c.count}" else price
    }

    private fun paintToggle() {
        ccTrack.setBackgroundResource(
            if (removeCc) R.drawable.bg_toggle_track_on else R.drawable.bg_toggle_track
        )
        val lp = ccKnob.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.CENTER_VERTICAL or (if (removeCc) Gravity.END else Gravity.START)
        lp.marginStart = if (removeCc) 0 else Ui.dp(ctx(), 3)
        lp.marginEnd = if (removeCc) Ui.dp(ctx(), 3) else 0
        ccKnob.layoutParams = lp
    }

    private fun toggleRemoveCc() {
        removeCc = !removeCc
        prefs.edit().putBoolean(KEY_REMOVE_CC, removeCc).apply()
        paintToggle()
        renderNumbers(shell.active())
        shell.toast(
            ctx().getString(if (removeCc) R.string.gn_cc_removed else R.string.gn_cc_kept)
        )
    }

    /** Number as shown in the list: with or without its leading country code. */
    private fun displayNumber(n: ActiveNumber): String {
        if (!removeCc) return n.number
        return CountryCodes.strip(n.number, n.countryCode)
    }

    private fun renderNumbers(list: List<ActiveNumber>) {
        numbersBox.removeAllViews()
        rowTimers.clear()
        countPill.text = list.size.toString()
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list.isEmpty()) return

        // Numbers are handed out with the same lifetime; trust the newest one.
        val newest = list.maxOfOrNull { it.assignedAt } ?: 0.0
        if (newest > 0.0) {
            val elapsed = (System.currentTimeMillis() / 1000.0 - newest).toLong()
            // Keep the full window unless the server already told us it is shorter.
            ttlSec = DEFAULT_TTL_SEC.coerceAtLeast(elapsed + 1)
        }

        val hasOtpByNumber = shell.events().groupBy { it.number }

        for (n in list) {
            val item = Ui.inflate(ctx(), R.layout.item_number, numbersBox)

            // Service badge: brand logo on a white tile, else coloured letter
            val tile = item.findViewById<View>(R.id.item_num_tile)
            val icon = item.findViewById<ImageView>(R.id.item_num_icon)
            val letter = item.findViewById<TextView>(R.id.item_num_service)
            val brand = Ui.brandIcon(n.serviceKey, n.service)
            if (brand != null) {
                tile.visibility = View.VISIBLE
                icon.visibility = View.VISIBLE
                letter.visibility = View.GONE
                icon.setImageResource(brand)
            } else {
                tile.visibility = View.GONE
                icon.visibility = View.GONE
                letter.visibility = View.VISIBLE
                letter.text = n.service.trim().take(1).uppercase().ifBlank { "?" }
                letter.backgroundTintList = ColorStateList.valueOf(
                    Color.parseColor(Ui.colorString(n.service, "#3b5998"))
                )
            }

            item.findViewById<TextView>(R.id.item_num_flag).text =
                n.flag.ifBlank { CountryCodes.flag(n.countryCode) }
            item.findViewById<TextView>(R.id.item_num_number).text = displayNumber(n)

            val copied = if (removeCc) displayNumber(n) else n.number
            item.findViewById<View>(R.id.item_num_copy).setOnClickListener {
                Ui.copy(ctx(), copied, "Number")
            }

            val status = item.findViewById<TextView>(R.id.item_num_status)
            val dot = item.findViewById<View>(R.id.item_num_dot)
            val hasOtp = hasOtpByNumber[n.number]?.isNotEmpty() == true
            if (hasOtp) {
                status.text = ctx().getString(R.string.gn_otp)
                status.setTextColor(Ui.color("#4CC38A", Color.GREEN))
                dot.setBackgroundResource(R.drawable.bg_dot_live)
            } else {
                status.text = ctx().getString(R.string.gn_wait)
                status.setTextColor(Ui.color("#E0A33C", Color.YELLOW))
                dot.setBackgroundResource(R.drawable.bg_dot_wait)
            }

            val timeView = item.findViewById<TextView>(R.id.item_num_time)
            val bar = item.findViewById<ProgressBar>(R.id.item_num_bar)
            rowTimers.add(RowTimer(timeView, bar, status, dot, n.assignedAt))

            numbersBox.addView(item)
        }

        // Paint instantly, then keep ticking.
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun onGetNumber() {
        val country = shell.selectedCountry()
        if (country == null) {
            shell.toast("Pick a service and country first")
            return
        }
        if (cooldownUntil > System.currentTimeMillis()) return

        shell.toast("Allocating $qty number(s)…")
        shell.assign(country, prefix, qty) { ok, err ->
            if (ok) {
                cooldownUntil = 0L
                rateBanner.visibility = View.GONE
                getBtn.isEnabled = true
                getBtn.alpha = 1f
            } else {
                applyCooldownFromError(err)
            }
        }
    }

    /** Turns a server "wait Ns" error into a visible countdown + disabled button. */
    private fun applyCooldownFromError(err: String) {
        val low = err.lowercase()
        val m = Regex("(\\d+)\\s*(?:s|sec|secs|second|seconds)").find(low)
        val wait = m?.groupValues?.get(1)?.toIntOrNull()
            ?: if ("wait" in low || "rate" in low || "limit" in low || "too many" in low) DEFAULT_COOLDOWN else 0
        if (wait <= 0) {
            shell.toast(err.ifBlank { "Could not allocate" })
            return
        }
        cooldownUntil = System.currentTimeMillis() + wait * 1000L
        rateBanner.visibility = View.VISIBLE
        rateText.text = ctx().getString(R.string.gn_ratelimit, wait)
        rateTime.text = "${wait}s"
        getBtn.isEnabled = false
        getBtn.alpha = 0.55f
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        shell.toast("Rate limited — wait ${wait}s")
    }

    private fun onChange() {
        if (shell.active().isEmpty()) {
            shell.toast("No active number to change")
            return
        }
        shell.toast("Requesting new number…")
        shell.changePortfolio(prefix) { ok, err ->
            shell.toast(if (ok) "Number changed" else (err.ifBlank { "Could not change" }))
        }
    }

    private fun onRemoveAll() {
        val list = shell.active()
        if (list.isEmpty()) {
            shell.toast("Nothing to release")
            return
        }
        AlertDialog.Builder(ctx())
            .setTitle("Release ${list.size} number(s)?")
            .setMessage("They return to stock and stop receiving OTPs.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Release") { _, _ -> releaseAt(0) }
            .show()
    }

    private fun releaseAt(index: Int) {
        val list = shell.active()
        if (index >= list.size) {
            shell.toast("Released")
            return
        }
        shell.releaseNumber(list[index].number) { releaseAt(index + 1) }
    }

    companion object {
        private const val PREFS = "smshub_prefs"
        private const val KEY_REMOVE_CC = "remove_cc"
        private const val DEFAULT_TTL_SEC = 20L * 60L
        private const val DEFAULT_COOLDOWN = 8
        private const val MAX_QTY = 50
        private val DEFAULT_SERVICE_COLOR = Color.parseColor("#F2743F")
    }
}