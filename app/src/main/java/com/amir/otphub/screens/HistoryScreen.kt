package com.amir.otphub.screens

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.amir.otphub.CountryCodes
import com.amir.otphub.OtpEvent
import com.amir.otphub.PortalConfig
import com.amir.otphub.Pulse
import com.amir.otphub.R
import com.amir.otphub.ShellHost
import com.amir.otphub.Ui
import java.util.Locale

/**
 * "History" screen: the last 24 hours of incoming OTPs across the user's
 * numbers, with a free-text filter, a "Remove CC" toggle and a CSV export.
 *
 * Each row mirrors the Get Number rows: service icon + flag + number on the
 * first line with the reward and age on the right, then the received code as
 * a tappable green pill underneath.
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
        newValue.text = moneyLine(fresh)
        dayValue.text = moneyLine(within24)
        render()
    }

    @SuppressLint("SetTextI18n")
    private fun moneyLine(events: List<OtpEvent>): String {
        val symbol = shell.symbol().ifBlank { "$" }
        val total = events.sumOf { rateFor(it) }
        return "+$symbol" + String.format(Locale.US, "%.3f", total)
    }

    /**
     * Per-OTP price shown in the history. The bridge's event stream doesn't
     * carry a reward, so the current catalog price for that service/country is
     * used; unknown pairs simply show no amount.
     */
    private fun rateFor(e: OtpEvent): Double {
        val services = shell.services()
        val service = services.firstOrNull {
            it.key.equals(e.service, true) || it.name.equals(e.service, true)
        }
        val country = service?.countries
            ?.firstOrNull { it.code.equals(e.countryCode, true) }
            ?: services.asSequence()
                .flatMap { it.countries.asSequence() }
                .firstOrNull { it.code.equals(e.countryCode, true) }
        return country?.price ?: 0.0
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
            val ctx = view.context

            // Service icon: brand glyph on a white tile, else a coloured letter.
            val icon = item.findViewById<ImageView>(R.id.item_hist_icon)
            val badge = item.findViewById<TextView>(R.id.item_hist_badge)
            val brand = Ui.brandIcon(e.service, e.service)
            if (brand != null) {
                icon.visibility = View.VISIBLE
                badge.visibility = View.GONE
                icon.setImageResource(brand)
            } else {
                icon.visibility = View.GONE
                badge.visibility = View.VISIBLE
                badge.text = e.service.trim().take(1).uppercase().ifBlank { "S" }
                badge.backgroundTintList = ColorStateList.valueOf(
                    Ui.color(Ui.colorString(e.service, "#2FBE7E"), Color.GREEN)
                )
                badge.setTextColor(Color.parseColor("#101418"))
            }

            item.findViewById<TextView>(R.id.item_hist_flag).text =
                e.flag.ifBlank { CountryCodes.flag(e.countryCode) }

            val number = displayNumber(e)
            item.findViewById<TextView>(R.id.item_hist_number).text = number
            item.findViewById<TextView>(R.id.item_hist_age).text = Ui.ageShort(e.ts)

            val rateView = item.findViewById<TextView>(R.id.item_hist_rate)
            val rate = rateFor(e)
            if (rate > 0.0) {
                rateView.visibility = View.VISIBLE
                rateView.text = "+" + Ui.money(shell.symbol(), rate, 3).trim()
            } else {
                rateView.visibility = View.GONE
            }

            val code = item.findViewById<TextView>(R.id.item_hist_code)
            if (e.otp.isBlank()) {
                code.visibility = View.GONE
            } else {
                code.visibility = View.VISIBLE
                code.text = e.otp
                code.typeface = Typeface.MONOSPACE
                // Green copy glyph inside the pill, like the Get Number rows.
                val glyph = ctx.getDrawable(R.drawable.ic_copy)?.mutate()
                glyph?.setTint(Ui.color("#4CC38A", Color.GREEN))
                val glyphSize = Ui.dp(ctx, 13)
                glyph?.setBounds(0, 0, glyphSize, glyphSize)
                code.setCompoundDrawablesRelative(null, null, glyph, null)
                code.compoundDrawablePadding = Ui.dp(ctx, 5)
                code.contentDescription = "${e.otp} — tap to copy"
                code.setOnClickListener { Ui.copyCode(ctx, e.otp) }
            }

            item.findViewById<View>(R.id.item_hist_copy_num).setOnClickListener {
                Ui.copy(ctx, number, "Number")
            }
            item.setOnClickListener { Ui.copy(ctx, number, "Number") }
            list.addView(item)
        }
    }

    /** Number as shown in the list, honouring the "Remove CC" toggle. */
    private fun displayNumber(e: OtpEvent): String =
        CountryCodes.format(e.number, e.countryCode, removeCc)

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
