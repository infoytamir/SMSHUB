package com.amir.otphub

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import org.json.JSONObject

/**
 * Signs the user in with their app key.
 *
 * Flow (see [BotApi]):
 *  1. the user sends `/key` in Telegram and the bot replies with a
 *     12-character key (they can rotate it there with the inline button),
 *  2. they paste the key into [keyInput] and tap Sign in,
 *  3. [BotApi.signInWithKey] exchanges it for a session token that
 *     [BotSession] stores, and [MainActivity] opens.
 *
 * The "Get key from bot" button deep-links to the bot so a signed-out user can
 * fetch their key without typing a command by hand.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var keyInput: EditText
    private lateinit var submitButton: Button
    private lateinit var openBotButton: Button
    private lateinit var progress: ProgressBar
    private lateinit var statusView: TextView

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
        openBotButton = findViewById(R.id.login_open_bot)
        progress = findViewById(R.id.login_progress)
        statusView = findViewById(R.id.login_status)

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
        openBotButton.setOnClickListener { openTelegram() }

        updateSubmitState()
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
        openBotButton.isEnabled = false
        progress.visibility = View.VISIBLE
        statusView.setText(R.string.login_checking)

        BotApi.signInWithKey(raw) { data, error ->
            busy = false
            progress.visibility = View.GONE
            submitButton.isEnabled = true
            openBotButton.isEnabled = true

            val bot = data?.optString("bot", "").orEmpty()
            if (bot.isNotEmpty()) saveBotUsername(bot)

            if (data != null && data.optBoolean("ok", false) &&
                data.optString("status") == "ready"
            ) {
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
        submitButton.isEnabled = normalize(keyInput.text.toString()).length == 12
    }

    private fun normalize(input: String): String =
        input.replace(Regex("[^A-Za-z0-9]"), "").uppercase()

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

    private companion object {
        const val KEY_BOT = "bot_username"
    }
}