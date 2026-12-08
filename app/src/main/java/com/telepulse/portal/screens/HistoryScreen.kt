package com.telepulse.portal.screens

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.telepulse.portal.OtpEvent
import com.telepulse.portal.R
import com.telepulse.portal.ShellHost
import com.telepulse.portal.Ui

/**
 * "History" screen: the last 24 hours of incoming OTPs across the user's
 * numbers, with a free-text filter and a CSV export.
 */
class HistoryScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(shell.context(), R.layout.fragment_history, null)

    private val newCount: TextView = view.findViewById(R.id.hs_new_count)
    private val dayCount: TextView = view.findViewById(R.id.hs_24h_count)
    private val list: LinearLayout = view.findViewById(R.id.hs_list)
    private val empty: TextView = view.findViewById(R.id.hs_empty)
    private val filter: EditText = view.findViewById(R.id.hs_filter)

    private var query = ""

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
    }

    fun refresh() {
        val now = System.currentTimeMillis() / 1000.0
        val all = shell.events()
        val within24 = all.filter { it.ts <= 0.0 || now - it.ts <= 86_400 }
        val fresh = all.filter { it.ts > 0.0 && now - it.ts <= 60 }
        newCount.text = "${fresh.size}"
        dayCount.text = "${within24.size}"
        render()
    }

    private fun render() {
        val now = System.currentTimeMillis() / 1000.0
        val all = shell.events()
            .filter { it.ts <= 0.0 || now - it.ts <= 86_400 }
            .sortedByDescending { it.ts }
            .filter { matches(it) }

        list.removeAllViews()
        empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE

        for (e in all) {
            val item = Ui.inflate(view.context, R.layout.item_history, list)

            item.findViewById<TextView>(R.id.item_hist_service).text =
                (if (e.flag.isNotBlank()) e.flag + " " else "") + e.service.ifBlank { "SMS" }
            item.findViewById<TextView>(R.id.item_hist_number).text = e.number
            item.findViewById<TextView>(R.id.item_hist_code).text = e.otp.ifBlank { "—" }
            item.findViewById<TextView>(R.id.item_hist_country).text = e.country.ifBlank { "" }
            item.findViewById<TextView>(R.id.item_hist_age).text = Ui.ageShort(e.ts)
            item.findViewById<TextView>(R.id.item_hist_rate).text = ""

            val num = e.number
            val code = e.otp
            item.findViewById<View>(R.id.item_hist_copy_num).setOnClickListener {
                Ui.copy(view.context, num, "Number")
            }
            item.findViewById<View>(R.id.item_hist_copy_code).setOnClickListener {
                Ui.copy(view.context, code, "OTP")
            }
            list.addView(item)
        }
    }

    private fun matches(e: OtpEvent): Boolean {
        if (query.isBlank()) return true
        return e.number.lowercase().contains(query) ||
            e.service.lowercase().contains(query) ||
            e.otp.lowercase().contains(query) ||
            e.country.lowercase().contains(query)
    }
}
