package com.amir.otphub.screens

import android.content.Context
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.amir.otphub.BotApi
import com.amir.otphub.Images
import com.amir.otphub.PortalConfig
import com.amir.otphub.R
import com.amir.otphub.ShellHost
import com.amir.otphub.Ui
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * Profile / account screen (opened from the sidebar).
 *
 * Shows the signed-in user (Telegram photo, name, @username, UID and bot),
 * the earned-balance card, the referral program and a small options list.
 */
class ProfileScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(shell.context(), R.layout.fragment_profile, null)

    private val avatarLetter: TextView = view.findViewById(R.id.prof_avatar_letter)
    private val avatar: ImageView = view.findViewById(R.id.prof_avatar)
    private val nameTv: TextView = view.findViewById(R.id.prof_name)
    private val usernameTv: TextView = view.findViewById(R.id.prof_username)
    private val uidTv: TextView = view.findViewById(R.id.prof_uid)
    private val botTv: TextView = view.findViewById(R.id.prof_bot)
    private val balanceTv: TextView = view.findViewById(R.id.prof_balance)
    private val currencyTv: TextView = view.findViewById(R.id.prof_currency)
    private val todayTv: TextView = view.findViewById(R.id.prof_today)
    private val totalTv: TextView = view.findViewById(R.id.prof_total)
    private val pendingTv: TextView = view.findViewById(R.id.prof_pending)
    private val refBonus: TextView = view.findViewById(R.id.prof_ref_bonus)
    private val refStats: TextView = view.findViewById(R.id.prof_ref_stats)
    private val refLink: TextView = view.findViewById(R.id.prof_ref_link)
    private val appearanceSub: TextView = view.findViewById(R.id.prof_appearance_sub)
    private val updateSub: TextView = view.findViewById(R.id.prof_update_sub)

    private var referralLink: String = ""

    init {
        view.findViewById<View>(R.id.prof_lang).setOnClickListener {
            shell.toast(ctx().getString(R.string.profile_lang_value))
        }
        view.findViewById<View>(R.id.prof_appearance).setOnClickListener {
            shell.onChangeTheme()
            refresh()
        }
        view.findViewById<View>(R.id.prof_keepalive).setOnClickListener {
            shell.enableKeepAlive()
        }
        view.findViewById<View>(R.id.prof_update).setOnClickListener {
            shell.toast(ctx().getString(R.string.profile_uptodate))
        }
        view.findViewById<View>(R.id.prof_signout).setOnClickListener { shell.signOut() }
        view.findViewById<View>(R.id.prof_ref_copy).setOnClickListener {
            if (referralLink.isNotBlank()) Ui.copy(ctx(), referralLink, "Referral")
        }
        updateSub.text = "${ctx().getString(R.string.app_name)} " +
            "${PortalConfig.VERSION_NAME} (${PortalConfig.VERSION_CODE})"
    }

    private fun ctx() = view.context

    fun refresh() {
        val c = ctx()
        val user = shell.user()
        val config = shell.config()

        val name = user.firstName.ifBlank {
            user.username.ifBlank { c.getString(R.string.app_name) }
        }
        nameTv.text = name
        usernameTv.text = if (user.username.isNotBlank()) "@${user.username}" else ""
        usernameTv.visibility = if (user.username.isNotBlank()) View.VISIBLE else View.GONE
        uidTv.text = if (user.id > 0) "UID ${user.id}" else ""
        botTv.text = if (config.botUsername.isNotBlank()) "Bot: @${config.botUsername}" else ""
        botTv.visibility = if (config.botUsername.isNotBlank()) View.VISIBLE else View.GONE

        avatarLetter.text = name.trim().take(1).uppercase().ifBlank { "U" }
        avatar.visibility = View.VISIBLE
        val proxy = Ui.avatarProxy(user.id, user.username)
        val primary = proxy.ifBlank { user.photoUrl }
        val second = user.photoUrl.takeIf { proxy.isNotBlank() && it.isNotBlank() }
        Images.loadCircle(primary, avatar, 0, second, user.displayName)

        balanceTv.text = Ui.money(shell.symbol(), user.balance)
        currencyTv.text = config.currency.ifBlank { "" }
        totalTv.text = user.totalOtps.toString()
        todayTv.text = todayOtps().toString()

        // Referral bonus pill (rate per OTP; shown as a % when it is a fraction).
        val rate = user.refRate
        if (rate > 0.0) {
            refBonus.text = if (rate <= 1.0) "${(rate * 100).roundToInt()}% Bonus"
            else "+${trimNumber(rate)} / OTP"
            refBonus.visibility = View.VISIBLE
        } else {
            refBonus.visibility = View.GONE
        }
        refStats.text = "${c.getString(R.string.profile_invited)}: ${user.totalRefers}  ·  " +
            "${c.getString(R.string.profile_earned)}: ${Ui.money(shell.symbol(), user.refIncome)}"

        appearanceSub.text = c.getString(
            if (isLightTheme(c)) R.string.profile_theme_light else R.string.profile_theme_dark
        )

        if (referralLink.isNotBlank()) refLink.text = referralLink

        loadPending()
        loadReferral()
    }

    private fun loadPending() {
        shell.loadWithdrawals { list ->
            val pending = list.filter { it.status == "pending" }.sumOf { it.amount }
            pendingTv.text = Ui.money(shell.symbol(), pending, 2)
        }
    }

    private fun loadReferral() {
        BotApi.refer { data, _ ->
            val link = data?.optString("link", "").orEmpty()
            if (link.isNotBlank()) {
                referralLink = link
                refLink.text = link
            }
        }
    }

    private fun todayOtps(): Int {
        if (shell.events().isEmpty()) return 0
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val startMs = cal.timeInMillis.toDouble()
        return shell.events().count { it.ts * 1000.0 >= startMs }
    }

    private fun isLightTheme(c: Context): Boolean =
        c.getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE)
            .getString(PortalConfig.KEY_APP_THEME, PortalConfig.THEME_DARK)
            ?.equals(PortalConfig.THEME_LIGHT, ignoreCase = true) == true

    private fun trimNumber(v: Double): String {
        val s = String.format(java.util.Locale.US, "%.4f", v)
        return s.trimEnd('0').trimEnd('.')
    }
}