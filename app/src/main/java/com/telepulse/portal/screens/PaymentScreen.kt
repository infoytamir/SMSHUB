package com.telepulse.portal.screens

import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.telepulse.portal.R
import com.telepulse.portal.ShellHost
import com.telepulse.portal.Ui
import com.telepulse.portal.Withdrawal

/**
 * "Payment" screen: balances at a glance, the "withdraw inside Telegram" note
 * and the withdrawal history with All / Pending / Paid filters.
 */
class PaymentScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(shell.context(), R.layout.fragment_payment, null)

    private val balance: TextView = view.findViewById(R.id.pay_balance)
    private val pending: TextView = view.findViewById(R.id.pay_pending)
    private val paid: TextView = view.findViewById(R.id.pay_paid)
    private val list: LinearLayout = view.findViewById(R.id.pay_list)
    private val empty: TextView = view.findViewById(R.id.pay_empty)

    private val tabAll: TextView = view.findViewById(R.id.pay_tab_all)
    private val tabPending: TextView = view.findViewById(R.id.pay_tab_pending)
    private val tabPaid: TextView = view.findViewById(R.id.pay_tab_paid)

    private var tab = "all"
    private var items: List<Withdrawal> = emptyList()
    private var lastLoad = 0L
    private var loading = false

    init {
        view.findViewById<View>(R.id.pay_open_bot).setOnClickListener { shell.openBot() }
        tabAll.setOnClickListener { setTab("all") }
        tabPending.setOnClickListener { setTab("pending") }
        tabPaid.setOnClickListener { setTab("paid") }
    }

    fun refresh() {
        balance.text = Ui.money(shell.symbol(), shell.user().balance)
        applyStats()
        paintTabs()
        // Debounced load so switching tabs does not hammer the bridge.
        val now = System.currentTimeMillis()
        if (!loading && (items.isEmpty() || now - lastLoad > 15_000)) {
            loading = true
            lastLoad = now
            shell.loadWithdrawals { data ->
                loading = false
                items = data
                applyStats()
                render()
            }
        } else {
            render()
        }
    }

    private fun applyStats() {
        val pend = items.filter { isPending(it) }.sumOf { it.amount }
        val done = items.filter { isPaid(it) }.sumOf { it.amount }
        pending.text = Ui.money(shell.symbol(), pend)
        paid.text = Ui.money(shell.symbol(), done)
    }

    private fun setTab(t: String) {
        tab = t
        paintTabs()
        render()
    }

    private fun paintTabs() {
        val onFg = Color.WHITE
        val offFg = Ui.color("#A6988D", Color.GRAY)
        fun paint(tv: TextView, on: Boolean) {
            tv.background = view.context.getDrawable(if (on) R.drawable.bg_btn_orange else R.drawable.bg_pill)
            tv.setTextColor(if (on) onFg else offFg)
        }
        paint(tabAll, tab == "all")
        paint(tabPending, tab == "pending")
        paint(tabPaid, tab == "paid")
    }

    private fun render() {
        val filtered = when (tab) {
            "pending" -> items.filter { isPending(it) }
            "paid" -> items.filter { isPaid(it) }
            else -> items
        }

        list.removeAllViews()
        empty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE

        for (w in filtered) {
            val item = Ui.inflate(view.context, R.layout.item_payment, list)
            item.findViewById<TextView>(R.id.item_pay_amount).text =
                Ui.money(shell.symbol(), w.amount)
            item.findViewById<TextView>(R.id.item_pay_meta).text =
                listOfNotNull(
                    w.method.takeIf { it.isNotBlank() },
                    w.account.takeIf { it.isNotBlank() }?.let { maskAccount(it) },
                    w.requestId.takeIf { it.isNotBlank() }
                ).joinToString("  ·  ")
            val statusTv = item.findViewById<TextView>(R.id.item_pay_status)
            statusTv.text = w.status.replace('_', ' ')
            statusTv.setTextColor(statusColor(w.status))
            item.findViewById<TextView>(R.id.item_pay_date).text = Ui.dateShort(w.ts)
            list.addView(item)
        }
    }

    private fun maskAccount(a: String): String =
        if (a.length <= 10) a else a.take(6) + "…" + a.takeLast(4)

    private fun isPending(w: Withdrawal): Boolean =
        w.status in setOf("pending", "processing", "auto_processing")

    private fun isPaid(w: Withdrawal): Boolean =
        w.status in setOf("paid", "approved")

    private fun statusColor(status: String): Int = when (status) {
        "paid", "approved" -> Color.parseColor("#4CC38A")
        "rejected", "failed" -> Color.parseColor("#E5533D")
        "processing", "auto_processing" -> Color.parseColor("#4C9BE5")
        else -> Color.parseColor("#E0A33C")
    }
}
