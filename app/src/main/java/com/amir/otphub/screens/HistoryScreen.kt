package com.amir.otphub.screens

import android.annotation.SuppressLint
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.amir.otphub.CountryCodes
import com.amir.otphub.OtpEvent
import com.amir.otphub.PortalConfig
import com.amir.otphub.Pulse
import com.amir.otphub.R
import com.amir.otphub.ShellHost
import com.amir.otphub.Ui

/**
 * "History" screen: the last 24 hours of incoming OTPs across the user's
 * numbers, with a free-text filter, a "Remove CC" toggle and a CSV export.
 */
class HistoryScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(shell.context(), R.layout.fragment_history, null)

    private val newCount: TextView = view.findViewById(R.id.hs_new_count)
    private val newValue: TextView = view.findViewById(R.id.hs_new_value)
    private val dayCount: TextView = view.findViewById(R.id.hs_24h_count)
    private val dayValue: TextView = view.findViewById(R.id.hs_24h_value)
    private val list: LinearLayout = view.findViewById(R.id.hs_list)
    private val empty: TextView = view.findViewById(R.id.hs_empty)
    private val filter: EditText = view.findViewById(R.id.hs_filter)
    private val ccTrack: FrameLayout = view.findViewById(R.id.hs_cc_track)
    private val ccKnob: View = view.findViewById(R.id.hs_cc_knob)

    private val prefs = shell.context()
        .getSharedPreferences(PortalConfig.PREFS, android.content.Context.MODE_PRIVATE)

    private var query = ""
    private var removeCc: Boolean = prefs.getBoolean(KEY_REMOVE_CC, false)

    init {
        filter.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty().trim().lowercase()
                render()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        view.findViewById<View>(R.id.hs_excel).setOnClickListener { shell.exportHistoryCsv() }
        view.findViewById<View>(R.id.hs_refresh).setOnClickListener { shell.refreshAll() }
        val livePill = view.findViewById<View>(R.id.hs_live)
        // The LIVE pill breathes so the rolling feed never looks frozen.
        Pulse.breathe(livePill, minAlpha = 0.58f, period = 1400L)
        livePill.setOnClickListener {
            livePill.animate().scaleX(0.93f).scaleY(0.93f).setDuration(90L)
                .withEndAction {
                    livePill.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                }.start()
            shell.refreshAll()
        }
        view.findViewById<View>(R.id.hs_cc).setOnClickListener {
            removeCc = !removeCc
            prefs.edit().putBoolean(KEY_REMOVE_CC, removeCc).apply()
            paintCcToggle()
            render()
        }
        paintCcToggle()
    }

    fun refresh() {
        val now = System.currentTimeMillis() / 1000.0
        val all = shell.events()
        val within24 = all.filter { it.ts > 0.0 && now - it.ts <= 86_400 }
        val fresh = all.filter { it.ts > 0.0 && now - it.ts <= 60 }
        newCount.text = "${fresh.size}"
        dayCount.text = "${within24.size}"
        newValue.text = moneyLine()
        dayValue.text = moneyLine()
        render()
    }

    @SuppressLint("SetTextI18n")
    private fun moneyLine(): String {
        val symbol = shell.symbol().ifBlank { "$" }
        return "+$symbol" + String.format(java.util.Locale.US, "%.3f", 0.0)
    }

    private fun paintCcToggle() {
        ccTrack.setBackgroundResource(
            if (removeCc) R.drawable.bg_toggle_track_on else R.drawable.bg_toggle_track
        )
        (ccKnob.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = if (removeCc) Gravity.END or Gravity.CENTER_VERTICAL
            else Gravity.START or Gravity.CENTER_VERTICAL
            ccKnob.layoutParams = lp
        }
    }

    private fun render() {
        val now = System.currentTimeMillis() / 1000.0
        val all = shell.events()
            .filter { it.ts > 0.0 && now - it.ts <= 86_400 }
            .sortedByDescending { it.ts }
            .filter { matches(it) }

        list.removeAllViews()
        empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE

        for (e in all) {
            val item = Ui.inflate(view.context, R.layout.item_history, list)

            item.findViewById<TextView>(R.id.item_hist_service).text =
                (if (e.flag.isNotBlank()) e.flag + " " else "") + e.service.ifBlank { "SMS" }
            item.findViewById<TextView>(R.id.item_hist_number).text = displayNumber(e)
            item.findViewById<TextView>(R.id.item_hist_code).text = e.otp.ifBlank { "—" }
            item.findViewById<TextView>(R.id.item_hist_country).text = e.country.ifBlank { "" }
            item.findViewById<TextView>(R.id.item_hist_age).text = Ui.ageShort(e.ts)
            item.findViewById<TextView>(R.id.item_hist_rate).text = ""

            val num = displayNumber(e)
            val code = e.otp
            item.findViewById<View>(R.id.item_hist_copy_num).setOnClickListener {
                Ui.copy(view.context, num, "Number")
            }
            item.setOnClickListener { Ui.copy(view.context, num, "Number") }
            item.findViewById<View>(R.id.item_hist_copy_code).setOnClickListener {
                Ui.copy(view.context, code, "OTP")
            }
            list.addView(item)
        }
    }

    /** Number with the international dial code removed when the toggle is on. */
    private fun displayNumber(e: OtpEvent): String =
        if (removeCc) CountryCodes.strip(e.number, e.countryCode) else e.number

    private fun matches(e: OtpEvent): Boolean {
        if (query.isBlank()) return true
        return e.number.lowercase().contains(query) ||
            e.service.lowercase().contains(query) ||
            e.otp.lowercase().contains(query) ||
            e.country.lowercase().contains(query)
    }

    private companion object {
        const val KEY_REMOVE_CC = "history_remove_cc"
    }
}
