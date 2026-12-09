package com.telepulse.portal.screens

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.telepulse.portal.ActiveNumber
import com.telepulse.portal.CountryCodes
import com.telepulse.portal.Country
import com.telepulse.portal.R
import com.telepulse.portal.ShellHost
import com.telepulse.portal.Ui

/**
 * "Get Number" home screen: balance + earn card, service/country selectors,
 * quantity stepper and the list of the user's currently allocated numbers with
 * any OTP codes that have arrived.
 *
 * Matches the reference layout: a coloured service badge, a flag for the
 * country, a "Quantity" stepper, the orange/teal Get Number + Change buttons and
 * a "Remove CC" toggle that hides the leading country code on every number.
 */
class GetNumberScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(
        shell.context(), R.layout.fragment_get_number, null
    )

    private val balance: TextView = view.findViewById(R.id.gn_balance)
    private val earn: TextView = view.findViewById(R.id.gn_earn)
    private val earnPill: View = view.findViewById(R.id.gn_earn_pill)
    private val serviceBadge: FrameLayout = view.findViewById(R.id.gn_service_badge)
    private val serviceBadgeText: TextView = view.findViewById(R.id.gn_service_badge_text)
    private val serviceTv: TextView = view.findViewById(R.id.gn_service)
    private val countryFlag: TextView = view.findViewById(R.id.gn_country_flag)
    private val countryTv: TextView = view.findViewById(R.id.gn_country)
    private val countrySub: TextView = view.findViewById(R.id.gn_country_sub)
    private val prefixTv: TextView = view.findViewById(R.id.gn_prefix)
    private val qtyValue: TextView = view.findViewById(R.id.gn_qty_value)
    private val getBtn: Button = view.findViewById(R.id.gn_get)
    private val qtyMinus: TextView = view.findViewById(R.id.gn_qty_minus)
    private val qtyPlus: TextView = view.findViewById(R.id.gn_qty_plus)
    private val countPill: TextView = view.findViewById(R.id.gn_count_pill)
    private val ccTrack: FrameLayout = view.findViewById(R.id.gn_cc_track)
    private val ccKnob: View = view.findViewById(R.id.gn_cc_knob)
    private val numbersBox: LinearLayout = view.findViewById(R.id.gn_numbers)
    private val empty: TextView = view.findViewById(R.id.gn_empty)

    private var qty = 1

    /** When true the leading country code is hidden on every number. */
    private var removeCc = false

    private val prefs by lazy {
        shell.context().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    init {
        removeCc = prefs.getBoolean(KEY_REMOVE_CC, false)

        view.findViewById<View>(R.id.gn_service_card).setOnClickListener { shell.pickService() }
        view.findViewById<View>(R.id.gn_country_card).setOnClickListener { shell.pickCountry() }
        qtyMinus.setOnClickListener {
            if (qty > 1) {
                qty--
                refresh()
            }
        }
        qtyPlus.setOnClickListener {
            if (qty < 10) {
                qty++
                refresh()
            }
        }
        earnPill.setOnClickListener { shell.openBot() }
        view.findViewById<View>(R.id.gn_get).setOnClickListener { onGetNumber() }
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
        paintToggle()
    }

    private var prefix = ""

    fun refresh() {
        val user = shell.user()
        balance.text = Ui.money(shell.symbol(), user.balance)
        earn.text = "+" + Ui.money(shell.symbol(), user.earned)
        paintToggle()

        val svc = shell.selectedService()
        if (svc != null) {
            serviceTv.text = svc.name
            serviceBadgeText.text = Ui.short(svc.name)
            serviceBadge.background = tintedBadge(Ui.color(svc.color, DEFAULT_SERVICE_COLOR))
        } else {
            serviceTv.text = "—"
            serviceBadgeText.text = "S"
            serviceBadge.background = tintedBadge(DEFAULT_SERVICE_COLOR)
        }

        val country = shell.selectedCountry()
        countryFlag.text = country?.let { CountryCodes.flag(it.code) } ?: "🌍"
        countryTv.text = country?.name ?: "—"
        countrySub.text = countrySubtitle(country)

        prefixTv.text = if (prefix.isBlank()) {
            view.context.getString(R.string.gn_quantity)
        } else {
            view.context.getString(R.string.gn_quantity) + "  ·  " + prefix
        }
        qtyValue.text = "$qty"
        getBtn.text = view.context.getString(R.string.gn_get_number_x, qty)

        val list = shell.active()
        countPill.text = "${list.size}"
        renderNumbers(list)
    }

    private fun countrySubtitle(c: Country?): String {
        if (c == null) return ""
        val price = Ui.rate(c.price)
        return if (c.count > 0) "$price  ·  ${c.count}" else price
    }

    private fun tintedBadge(color: Int): android.graphics.drawable.Drawable? {
        val d = view.context.getDrawable(R.drawable.bg_service_badge)?.mutate()
        d?.setTint(color)
        return d
    }

    private fun paintToggle() {
        ccTrack.setBackgroundResource(
            if (removeCc) R.drawable.bg_toggle_track_on else R.drawable.bg_toggle_track
        )
        val lp = ccKnob.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.CENTER_VERTICAL or (if (removeCc) Gravity.END else Gravity.START)
        lp.marginStart = if (removeCc) 0 else Ui.dp(view.context, 3)
        lp.marginEnd = if (removeCc) Ui.dp(view.context, 3) else 0
        ccKnob.layoutParams = lp
    }

    private fun toggleRemoveCc() {
        removeCc = !removeCc
        prefs.edit().putBoolean(KEY_REMOVE_CC, removeCc).apply()
        paintToggle()
        renderNumbers(shell.active())
        shell.toast(
            view.context.getString(
                if (removeCc) R.string.gn_cc_removed else R.string.gn_cc_kept
            )
        )
    }

    /** Number as shown in the list: with or without its leading country code. */
    private fun displayNumber(n: ActiveNumber): String {
        if (!removeCc) return n.number
        return CountryCodes.strip(n.number, n.countryCode)
    }

    private fun renderNumbers(list: List<ActiveNumber>) {
        numbersBox.removeAllViews()
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        for (n in list) {
            val item = Ui.inflate(view.context, R.layout.item_number, numbersBox)
            val flag = n.flag.ifBlank { CountryCodes.flag(n.countryCode) }
            item.findViewById<TextView>(R.id.item_num_flag).text = flag
            item.findViewById<TextView>(R.id.item_num_service).text = n.service
            item.findViewById<TextView>(R.id.item_num_status).text = "live"
            item.findViewById<TextView>(R.id.item_num_number).text = displayNumber(n)
            item.findViewById<TextView>(R.id.item_num_meta).text =
                listOfNotNull(
                    n.country.takeIf { it.isNotBlank() },
                    Ui.money(shell.symbol(), n.rate, 4) + " " + view.context.getString(R.string.gn_price_each),
                    "${n.otpCount} OTP",
                    Ui.ageShort(n.assignedAt) + " ago"
                ).joinToString("  ·  ")

            val copied = if (removeCc) displayNumber(n) else n.number
            item.findViewById<View>(R.id.item_num_copy).setOnClickListener {
                Ui.copy(view.context, copied, "Number")
            }

            val codes = item.findViewById<LinearLayout>(R.id.item_num_codes)
            codes.removeAllViews()
            val matches = shell.events().filter { it.number == n.number }
            if (matches.isEmpty()) {
                codes.visibility = View.GONE
            } else {
                codes.visibility = View.VISIBLE
                for (e in matches.take(4)) {
                    val chip = Ui.codeChip(view.context, e.otp.ifBlank { "••••" }, live = true)
                    chip.setOnClickListener { Ui.copy(view.context, e.otp) }
                    val lp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    lp.marginEnd = Ui.dp(view.context, 8)
                    codes.addView(chip, lp)
                }
            }
            numbersBox.addView(item)
        }
    }

    private fun onGetNumber() {
        val country = shell.selectedCountry()
        if (country == null) {
            shell.toast("Pick a service and country first")
            return
        }
        shell.toast("Allocating…")
        shell.assign(country, prefix, qty) { ok, err ->
            shell.toast(if (ok) "Number(s) allocated" else (err.ifBlank { "Could not allocate" }))
        }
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
        AlertDialog.Builder(view.context)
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
        private val DEFAULT_SERVICE_COLOR = Color.parseColor("#F2743F")
    }
}
