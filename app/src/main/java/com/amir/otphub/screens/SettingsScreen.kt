package com.amir.otphub.screens

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.amir.otphub.Images
import com.amir.otphub.PortalConfig
import com.amir.otphub.R
import com.amir.otphub.ShellHost
import com.amir.otphub.Ui

/**
 * Overflow / "menu" screen: account summary plus theme, refresh and sign-out
 * controls. Reached from the header hamburger.
 */
class SettingsScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(shell.context(), R.layout.fragment_settings, null)

    private val userTv: TextView = view.findViewById(R.id.set_user)
    private val avatar: ImageView = view.findViewById(R.id.set_avatar)
    private val avatarLetter: TextView = view.findViewById(R.id.set_avatar_letter)
    private val metaTv: TextView = view.findViewById(R.id.set_meta)
    private val balanceTv: TextView = view.findViewById(R.id.set_balance)
    private val otpsTv: TextView = view.findViewById(R.id.set_otps)

    init {
        view.findViewById<View>(R.id.set_theme).setOnClickListener { shell.onChangeTheme() }
        view.findViewById<View>(R.id.set_refresh).setOnClickListener {
            shell.toast("Refreshing…")
            shell.refreshAll()
        }
        view.findViewById<View>(R.id.set_signout).setOnClickListener { shell.signOut() }
        view.findViewById<TextView>(R.id.set_version).text =
            "${shell.context().getString(R.string.app_name)} ${PortalConfig.VERSION_NAME}"
    }

    fun refresh() {
        val user = shell.user()
        userTv.text = user.displayName
        avatarLetter.text = user.displayName.trim().take(1).uppercase().ifBlank { "U" }
        val proxy = Ui.avatarProxy(user.id, user.username)
        val primary = proxy.ifBlank { user.photoUrl }
        val second = user.photoUrl.takeIf { proxy.isNotBlank() && it.isNotBlank() }
        Images.loadCircle(primary, avatar, 0, second, user.displayName)
        val idText = if (user.id > 0) "ID ${maskId(user.id)}" else "—"
        val refText = if (user.refLevel.isNotBlank()) "  ·  ${user.refLevel}" else ""
        metaTv.text = idText + refText
        balanceTv.text = Ui.money(shell.symbol(), user.balance)
        otpsTv.text = "${user.totalOtps}"
    }

    private fun maskId(id: Long): String {
        val s = id.toString()
        return if (s.length <= 6) s else s.take(3) + "***" + s.takeLast(3)
    }
}
