package com.telepulse.portal.screens

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.telepulse.portal.ActiveNumber
import com.telepulse.portal.OtpEvent
import com.telepulse.portal.R
import com.telepulse.portal.ShellHost
import com.telepulse.portal.Ui

/**
 * "Get Number" home screen: balance card, service/country selectors, prefix,
 * quantity stepper and the list of the user's currently allocated numbers with
 * any OTP codes that have arrived.
 */
class GetNumberScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(
        shell.context(), R.layout.fragment_get_number, null
    )

    private val balance: TextView = view.findViewById(R.id.gn_balance)
    private val otps: TextView = view.findViewById(R.id.gn_otps)
    private val serviceTv: TextView = view.findViewById(R.id.gn_service)
    private val countryTv: TextView = view.findViewById(R.id.gn_country)
    private val prefixTv: TextView = view.findViewById(R.id.gn_prefix)
    private val qtyValue: TextView = view.findViewById(R.id.gn_qty_value)
    private val qtyMinus: TextView = view.findViewById(R.id.gn_qty_minus)
    private val qtyPlus: TextView = view.findViewById(R.id.gn_qty_plus)
    private val countPill: TextView = view.findViewById(R.id.gn_count_pill)
    private val numbersBox: LinearLayout = view.findViewById(R.id.gn_numbers)
    private val empty: TextView = view.findViewById(R.id.gn_empty)

    private var qty = 1
    private var prefix = ""

    init {
        view.findViewById<View>(R.id.gn_service).setOnClickListener { shell.pickService() }
        view.findViewById<View>(R.id.gn_country).setOnClickListener { shell.pickCountry() }
        view.findViewById<View>(R.id.gn_prefix).setOnClickListener {
            shell.pickPrefix(prefix) { value ->
                prefix = value
                refresh()
            }
        }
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
        view.findViewById<View>(R.id.gn_get).setOnClickListener { onGetNumber() }
        view.findViewById<View>(R.id.gn_change).setOnClickListener { onChange() }
        view.findViewById<View>(R.id.gn_remove_cc).setOnClickListener { onRemoveAll() }
    }

    fun refresh() {
        val user = shell.user()
        balance.text = Ui.money(shell.symbol(), user.balance)
        otps.text = "${user.totalOtps} OTP"

        val svc = shell.selectedService()
        serviceTv.text = svc?.let { (if (it.icon.isNotBlank()) it.icon + " " else "") + it.name } ?: "—"
        val country = shell.selectedCountry()
        countryTv.text = country?.let { c ->
            val flag = if (c.flag.isNotBlank()) "${c.flag} " else ""
            "$flag${c.name}"
        } ?: "—"

        prefixTv.text = if (prefix.isBlank()) "auto" else prefix
        qtyValue.text = "$qty"

        val list = shell.active()
        countPill.text = "${list.size}"
        renderNumbers(list)
    }

    private fun renderNumbers(list: List<ActiveNumber>) {
        numbersBox.removeAllViews()
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        for (n in list) {
            val item = Ui.inflate(view.context, R.layout.item_number, numbersBox)
            item.findViewById<TextView>(R.id.item_num_service).text =
                (if (n.flag.isNotBlank()) n.flag + " " else "") + n.service
            item.findViewById<TextView>(R.id.item_num_status).text = "live"
            item.findViewById<TextView>(R.id.item_num_number).text = n.number
            item.findViewById<TextView>(R.id.item_num_meta).text =
                listOfNotNull(
                    n.country.takeIf { it.isNotBlank() },
                    Ui.money(shell.symbol(), n.rate, 4) + " " + view.context.getString(R.string.gn_price_each),
                    "${n.otpCount} OTP",
                    Ui.ageShort(n.assignedAt) + " ago"
                ).joinToString("  ·  ")

            item.findViewById<View>(R.id.item_num_copy).setOnClickListener {
                Ui.copy(view.context, n.number, "Number")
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
}
