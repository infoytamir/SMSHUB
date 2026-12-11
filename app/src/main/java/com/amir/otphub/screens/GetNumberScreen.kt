package com.amir.otphub.screens

import com.amir.otphub.ConfirmDialog

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.amir.otphub.ActiveNumber
import com.amir.otphub.Country
import com.amir.otphub.CountryCodes
import com.amir.otphub.OtpEvent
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
    private val getBtn: View = view.findViewById(R.id.gn_get)
    private val getLabel: TextView = view.findViewById(R.id.gn_get_label)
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
        val assignedAt: Double,
        val expiresAt: Double,
        val hasOtp: Boolean
    )

    private val rowTimers = mutableListOf<RowTimer>()
    private val seenOtps = HashMap<String, String>()
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            val nowMs = System.currentTimeMillis()
            val nowSec = nowMs / 1000.0

            for (r in rowTimers) {
                if (r.expiresAt > 0.0) {
                    val remain = (r.expiresAt - nowSec).coerceAtLeast(0.0)
                    val total = (r.expiresAt - r.assignedAt).coerceAtLeast(1.0)
                    r.time.text = Ui.clock(remain.toLong())
                    r.bar.progress = ((remain / total) * 100).toInt().coerceIn(0, 100)
                    if (remain <= 0.0 && !r.hasOtp) {
                        r.status.text = ctx().getString(R.string.gn_expired)
                        r.status.setTextColor(Ui.color("#5C5D66", Color.GRAY))
                        r.dot.setBackgroundResource(R.drawable.bg_dot_off)
                        r.bar.progressTintList =
                            ColorStateList.valueOf(Ui.color("#5C5D66", Color.GRAY))
                    }
                } else {
                    // Server has no expiry timer configured: the number stays
                    // active, so show a full bar and an "unlimited" clock.
                    r.time.text = "∞"
                    r.bar.progress = 100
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

    private fun maxQty(): Int = shell.config().numReq.coerceIn(1, 20)

    fun refresh() {
        val max = maxQty()
        if (qty > max) qty = max

        val user = shell.user()
        balance.text = Ui.money(shell.symbol(), user.balance)
        currency.text = shell.config().currency.trim()
        earn.text = "+" + Ui.money(shell.symbol(), user.earned)
        paintToggle()

        // ---- Service selector (brand logo on a white tile, else letter badge)
        val svc = shell.selectedService()
        val brand = svc?.let { Ui.brandIcon(it.key, it.name) }
        if (svc != null) {
            serviceTv.text = svc.name
            serviceSub.text = ctx().getString(R.string.gn_service)
            if (brand != null) {
                serviceTile.visibility = View.GONE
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
        getLabel.text = ctx().getString(R.string.gn_get_number_x, qty)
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
    private fun dp(value: Int): Int = Ui.dp(ctx(), value)

    /** Digits of a phone number, so "+92 300..." and "92300..." match. */
    private fun digitsOnly(value: String): String =
        value.filter { it.isDigit() }

    /**
     * Finds the newest OTP for [number]. Active numbers and OTP events can be
     * formatted differently (`+92300...` vs `92300...`), so the exact
     * comparison is done on digits and a short country-code gap is tolerated.
     */
    private fun latestOtpFor(
        events: List<OtpEvent>,
        number: String,
        assignedAt: Double
    ): OtpEvent? {
        val want = digitsOnly(number)
        if (want.isEmpty()) return null
        val candidates = events.filter {
            it.otp.isNotBlank() && it.number.isNotBlank() &&
                (assignedAt <= 0.0 || it.ts <= 0.0 || it.ts >= assignedAt - 2.0)
        }
        val exact = candidates.filter { digitsOnly(it.number) == want }
        if (exact.isNotEmpty()) return exact.maxByOrNull { it.ts }
        return candidates.filter {
            val got = digitsOnly(it.number)
            (got.endsWith(want) || want.endsWith(got)) &&
                kotlin.math.abs(got.length - want.length) <= 4
        }.maxByOrNull { it.ts }
    }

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

        val events = shell.events()

        for (n in list) {
            val item = Ui.inflate(ctx(), R.layout.item_number, numbersBox)

            // Service badge: brand logo on a white tile, else coloured letter
            val tile = item.findViewById<View>(R.id.item_num_tile)
            val icon = item.findViewById<ImageView>(R.id.item_num_icon)
            val letter = item.findViewById<TextView>(R.id.item_num_service)
            val brand = Ui.brandIcon(n.serviceKey, n.service)
            if (brand != null) {
                tile.visibility = View.GONE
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
            // Tapping anywhere on the row copies the number too.
            item.setOnClickListener { Ui.copy(ctx(), copied, "Number") }

            val status = item.findViewById<TextView>(R.id.item_num_status)
            val dot = item.findViewById<View>(R.id.item_num_dot)
            // Newest code wins: events may arrive in any order, and a number
            // can receive several messages within its window.
            val latestOtp = latestOtpFor(events, n.number, n.assignedAt)
            if (latestOtp != null) {
                // The waiting label turns into the arriving code itself;
                // tapping the chip copies that OTP (the row keeps copying the
                // number, so both actions stay one tap away).
                status.text = latestOtp.otp
                status.setTextColor(Ui.color("#4CC38A", Color.GREEN))
                status.setTextSize(
                    if (latestOtp.otp.length > 8) 12f else 15f
                )
                status.letterSpacing = 0.08f
                status.typeface = Typeface.MONOSPACE
                status.gravity = Gravity.CENTER
                status.minHeight = dp(28)
                status.setPadding(dp(10), dp(3), dp(10), dp(3))
                // Small copy glyph inside the pill, exactly like the preview:
                // tapping anywhere on the pill (icon included) copies the code.
                val copyGlyph = ctx().getDrawable(R.drawable.ic_copy)?.mutate()
                copyGlyph?.setTint(Ui.color("#4CC38A", Color.GREEN))
                copyGlyph?.setBounds(0, 0, dp(13), dp(13))
                status.setCompoundDrawablesRelative(null, null, copyGlyph, null)
                status.compoundDrawablePadding = dp(5)
                status.setBackgroundResource(R.drawable.bg_otp_chip)
                dot.visibility = View.GONE
                status.setOnClickListener {
                    // Only the digits go to the clipboard; the toast shows the
                    // bare code so nothing else has to be deleted after pasting.
                    Ui.copyCode(ctx(), latestOtp.otp)
                }
                status.contentDescription = "${latestOtp.otp} — tap to copy"
                dot.setBackgroundResource(R.drawable.bg_dot_live)

                // Pop the chip once per new code (the row is rebuilt on every
                // poll, so the tag tells us whether this code is really new).
                if (seenOtps[n.number] != latestOtp.otp) {
                    seenOtps[n.number] = latestOtp.otp
                    status.alpha = 0f
                    status.scaleX = 0.82f
                    status.scaleY = 0.82f
                    status.animate().alpha(1f).scaleX(1f).scaleY(1f)
                        .setDuration(220L).start()
                }
            } else {
                status.text = ctx().getString(R.string.gn_wait)
                status.setTextColor(Ui.color("#E0A33C", Color.YELLOW))
                status.setTextSize(11f)
                status.letterSpacing = 0f
                status.typeface = Typeface.DEFAULT_BOLD
                status.setPadding(0, 0, 0, 0)
                status.minHeight = 0
                status.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    null, null, null, null
                )
                status.compoundDrawablePadding = 0
                status.background = null
                dot.visibility = View.VISIBLE
                status.setOnClickListener(null)
                status.contentDescription = ctx().getString(R.string.gn_wait)
                seenOtps.remove(n.number)
                dot.setBackgroundResource(R.drawable.bg_dot_wait)
            }

            val timeView = item.findViewById<TextView>(R.id.item_num_time)
            val bar = item.findViewById<ProgressBar>(R.id.item_num_bar)
            rowTimers.add(
                RowTimer(
                    timeView, bar, status, dot, n.assignedAt, n.expiresAt,
                    hasOtp = latestOtp != null
                )
            )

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
        ConfirmDialog.show(
            ctx(),
            title = "Release ${list.size} number(s)?",
            message = "They return to stock and stop receiving OTPs.",
            confirmLabel = "Release",
            iconRes = R.drawable.ic_logout,
            danger = true
        ) { releaseAt(0) }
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
        private const val DEFAULT_COOLDOWN = 8
        private val DEFAULT_SERVICE_COLOR = Color.parseColor("#F2743F")
    }
}