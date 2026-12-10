package com.amir.otphub

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import org.json.JSONArray

/**
 * Signs the user in with their app key.
 *
 * Flow (see [BotApi]):
 *  1. the user sends `/key` in Telegram and the bot replies with a
 *     12-character key (they can rotate it there with the inline button),
 *  2. they paste the key into [keyInput] and tap Connect Portal,
 *  3. [BotApi.signInWithKey] exchanges it for a session token that
 *     [BotSession] stores, and [MainActivity] opens.
 *
 * Keys that signed in successfully are remembered in the local "Key Vault" so
 * switching between bots does not require retyping them.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var keyInput: EditText
    private lateinit var submitButton: TextView
    private lateinit var pasteButton: TextView
    private lateinit var openBotButton: View
    private lateinit var progress: ProgressBar
    private lateinit var statusView: TextView

    private lateinit var savedList: LinearLayout
    private lateinit var savedEmpty: TextView
    private lateinit var savedCount: TextView

    private lateinit var themeIcon: ImageView
    private lateinit var themeLabel: TextView

    /** Bot username, loaded from prefs or from the bridge (`auth_bot`). */
    private var botUsername: String = ""

    /** True while a sign-in request is in flight, so taps cannot pile up. */
    private var busy: Boolean = false

    /** Guards the auto-formatter against re-entering itself. */
    private var formatting: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        BotSession.attach(this)

        // Already signed in (e.g. the user tapped the icon again): skip the
        // key screen entirely.
        if (BotSession.isSignedIn()) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        keyInput = findViewById(R.id.login_key)
        submitButton = findViewById(R.id.login_submit)
        pasteButton = findViewById(R.id.login_paste)
        openBotButton = findViewById(R.id.login_open_bot)
        progress = findViewById(R.id.login_progress)
        statusView = findViewById(R.id.login_status)
        savedList = findViewById(R.id.login_saved_list)
        savedEmpty = findViewById(R.id.login_saved_empty)
        savedCount = findViewById(R.id.login_saved_count)
        themeIcon = findViewById(R.id.login_theme_icon)
        themeLabel = findViewById(R.id.login_theme_label)

        // This screen is always dark; keep the system bars readable.
        window.statusBarColor = Color.parseColor("#0F0F13")
        window.navigationBarColor = Color.parseColor("#0F0F13")
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        keyInput.addTextChangedListener(formatter)
        keyInput.setOnEditorActionListener { _, _, _ ->
            signIn()
            true
        }
        submitButton.setOnClickListener { signIn() }
        pasteButton.setOnClickListener { pasteFromClipboard() }
        openBotButton.setOnClickListener { openTelegram() }
        findViewById<View>(R.id.login_lang).setOnClickListener { showLanguageDialog() }
        findViewById<View>(R.id.login_theme).setOnClickListener { toggleTheme() }

        paintThemePill()
        updateSubmitState()
        renderVault()
        loadBotUsername()
    }

    // -----------------------------------------------------------------------
    // Sign in
    // -----------------------------------------------------------------------

    private fun signIn() {
        if (busy) return
        val raw = normalize(keyInput.text.toString())
        if (raw.length != 12) {
            statusView.setText(R.string.login_key_incomplete)
            return
        }

        busy = true
        submitButton.isEnabled = false
        submitButton.alpha = 0.55f
        openBotButton.isEnabled = false
        progress.visibility = View.VISIBLE
        statusView.setText(R.string.login_checking)

        BotApi.signInWithKey(raw) { data, error ->
            busy = false
            progress.visibility = View.GONE
            submitButton.isEnabled = true
            submitButton.alpha = 1f
            openBotButton.isEnabled = true

            val bot = data?.optString("bot", "").orEmpty()
            if (bot.isNotEmpty()) saveBotUsername(bot)

            if (data != null && data.optBoolean("ok", false) &&
                data.optString("status") == "ready"
            ) {
                rememberKey(raw)
                statusView.setText(R.string.login_success)
                startActivity(Intent(this, MainActivity::class.java))
                finish()
                return@signInWithKey
            }

            val message = error
                ?: data?.optString("error", "")?.takeIf { it.isNotBlank() }
                ?: getString(R.string.login_error_generic)
            statusView.text = message
        }
    }

    // -----------------------------------------------------------------------
    // Key formatting: "abcd1234efgh" -> "ABCD-1234-EFGH"
    // -----------------------------------------------------------------------

    private val formatter = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

        override fun afterTextChanged(s: Editable?) {
            if (formatting) return
            val raw = normalize(s?.toString().orEmpty()).take(12)
            val pretty = raw.chunked(4).joinToString("-")
            if (pretty != s?.toString()) {
                formatting = true
                keyInput.setText(pretty)
                keyInput.setSelection(pretty.length)
                formatting = false
            }
            updateSubmitState()
        }
    }

    private fun updateSubmitState() {
        val ready = normalize(keyInput.text.toString()).length == 12
        submitButton.isEnabled = ready && !busy
        submitButton.alpha = if (ready) 1f else 0.5f
    }

    private fun normalize(input: String): String =
        input.replace(Regex("[^A-Za-z0-9]"), "").uppercase()

    private fun pretty(key: String): String =
        normalize(key).take(12).chunked(4).joinToString("-")

    private fun fillKey(raw: String) {
        val key = normalize(raw).take(12)
        if (key.isEmpty()) return
        keyInput.setText(pretty(key))
        keyInput.setSelection(keyInput.text.length)
    }

    // -----------------------------------------------------------------------
    // Clipboard
    // -----------------------------------------------------------------------

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val raw = normalize(text)
        if (raw.length < 12) {
            statusView.setText(R.string.login_clipboard_empty)
            return
        }
        statusView.text = ""
        fillKey(raw)
    }

    // -----------------------------------------------------------------------
    // Key vault
    // -----------------------------------------------------------------------

    private fun savedKeys(): List<String> {
        val raw = prefs().getString(KEY_VAULT, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val k = normalize(arr.optString(i, "")).take(12)
                    if (k.length == 12) add(k)
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun rememberKey(key: String) {
        val list = savedKeys().toMutableList()
        list.remove(key)
        list.add(0, key)
        while (list.size > 5) list.removeAt(list.size - 1)
        prefs().edit().putString(KEY_VAULT, JSONArray(list).toString()).apply()
        renderVault()
    }

    private fun removeKey(key: String) {
        val list = savedKeys().toMutableList()
        list.remove(key)
        prefs().edit().putString(KEY_VAULT, JSONArray(list).toString()).apply()
    }

    private fun renderVault() {
        val keys = savedKeys()
        savedCount.text = keys.size.toString()
        savedEmpty.visibility = if (keys.isEmpty()) View.VISIBLE else View.GONE
        savedList.removeAllViews()

        for (key in keys) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_login_outline_pill)
                setPadding(dp(12), dp(8), dp(6), dp(8))
            }
            val label = TextView(this).apply {
                text = pretty(key)
                typeface = Typeface.MONOSPACE
                setTextColor(Color.parseColor("#F7F1EA"))
                textSize = 13.5f
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    statusView.text = ""
                    fillKey(key)
                }
            }
            val remove = TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor("#A6988D"))
                textSize = 14f
                setPadding(dp(10), dp(2), dp(10), dp(2))
                setOnClickListener {
                    removeKey(key)
                    Ui.toast(this@LoginActivity, getString(R.string.login_key_removed))
                    renderVault()
                }
            }
            row.addView(label)
            row.addView(remove)
            row.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            savedList.addView(row)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // -----------------------------------------------------------------------
    // Language + theme (visual parity with the portal)
    // -----------------------------------------------------------------------

    private fun showLanguageDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.login_language)
            .setItems(arrayOf(getString(R.string.login_english))) { dialog, _ ->
                dialog.dismiss()
            }
            .show()
    }

    private fun paintThemePill() {
        val dark = currentTheme() == PortalConfig.THEME_DARK
        themeIcon.setImageResource(if (dark) R.drawable.ic_sun else R.drawable.ic_moon)
        themeIcon.imageTintList = ColorStateList.valueOf(
            Color.parseColor(if (dark) "#F2743F" else "#4C9BE5")
        )
        themeLabel.setText(if (dark) R.string.login_dark else R.string.login_light)
    }

    private fun toggleTheme() {
        val next = if (currentTheme() == PortalConfig.THEME_DARK) {
            PortalConfig.THEME_LIGHT
        } else {
            PortalConfig.THEME_DARK
        }
        appPrefs().edit().putString(PortalConfig.KEY_APP_THEME, next).apply()
        paintThemePill()
    }

    private fun currentTheme(): String =
        appPrefs().getString(PortalConfig.KEY_APP_THEME, PortalConfig.THEME_DARK)
            ?: PortalConfig.THEME_DARK

    // -----------------------------------------------------------------------
    // Bot link
    // -----------------------------------------------------------------------

    private fun loadBotUsername() {
        botUsername = prefs().getString(KEY_BOT, "").orEmpty()
        if (botUsername.isNotEmpty()) return
        BotApi.botInfo { data, _ ->
            val bot = data?.optString("bot", "").orEmpty()
            if (bot.isNotEmpty()) saveBotUsername(bot)
        }
    }

    private fun saveBotUsername(name: String) {
        botUsername = name
        prefs().edit().putString(KEY_BOT, name).apply()
    }

    /** Opens `https://t.me/<bot>?start=key` so the bot replies with the key. */
    private fun openTelegram() {
        if (botUsername.isBlank()) {
            statusView.setText(R.string.login_bot_missing)
            loadBotUsername()
            return
        }
        val url = "https://t.me/$botUsername?start=key"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (t: Throwable) {
            statusView.setText(R.string.login_no_telegram)
        }
    }

    private fun prefs() = getSharedPreferences("smshub_login", MODE_PRIVATE)

    private fun appPrefs() = getSharedPreferences(PortalConfig.PREFS, MODE_PRIVATE)

    private companion object {
        const val KEY_BOT = "bot_username"
        const val KEY_VAULT = "saved_keys"
    }
}
