package com.telepulse.portal

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.CountDownTimer
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import org.json.JSONObject

/**
 * Pairs the app with the owner's Telegram bot.
 *
 * Flow (see [BotApi]):
 *  1. ask `api.php` for a 6-digit code ([BotApi.requestPairingCode]),
 *  2. show it with a one-tap "Open Telegram" button,
 *  3. poll until the user sends `/login <code>` in the bot,
 *  4. the bot mints a token, [BotSession] stores it, and [MainActivity] opens.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var codeView: TextView
    private lateinit var statusView: TextView
    private lateinit var progress: ProgressBar
    private lateinit var openBotButton: Button
    private lateinit var retryButton: Button

    /** Current pairing code, "" until the first successful `auth_start`. */
    private var code: String = ""

    /** Bot username returned by the bridge (used for the t.me link). */
    private var botUsername: String = ""

    /** Companion secret for this code (`auth_start` -> `key`). */
    private var pairingKey: String = ""

    private var pollTimer: CountDownTimer? = null

    /** True while a poll/start request is in flight, so taps cannot pile up. */
    private var busy: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        BotSession.attach(this)

        // Already paired (e.g. the user tapped the icon again): skip the code
        // screen entirely instead of asking for a fresh pairing.
        if (BotSession.isSignedIn()) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        codeView = findViewById(R.id.login_code)
        statusView = findViewById(R.id.login_status)
        progress = findViewById(R.id.login_progress)
        openBotButton = findViewById(R.id.login_open_bot)
        retryButton = findViewById(R.id.login_retry)

        // This screen is always dark; keep the system bars readable.
        window.statusBarColor = Color.parseColor("#16131A")
        window.navigationBarColor = Color.parseColor("#16131A")
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        openBotButton.setOnClickListener { openTelegram() }
        retryButton.setOnClickListener { startPairing() }

        startPairing()
    }

    override fun onDestroy() {
        stopPolling()
        super.onDestroy()
    }

    // -----------------------------------------------------------------------
    // Pairing
    // -----------------------------------------------------------------------

    private fun startPairing() {
        stopPolling()
        busy = true
        code = ""
        botUsername = ""
        pairingKey = ""
        codeView.text = getString(R.string.login_code_pending)
        openBotButton.isEnabled = false
        retryButton.visibility = View.GONE
        progress.visibility = View.VISIBLE
        statusView.text = getString(R.string.login_connecting)

        BotApi.requestPairingCode { data, error ->
            busy = false
            if (data == null) {
                progress.visibility = View.GONE
                statusView.text = error ?: getString(R.string.login_error_generic)
                retryButton.visibility = View.VISIBLE
                return@requestPairingCode
            }
            code = data.optString("code", "")
            botUsername = data.optString("bot", "")
            pairingKey = data.optString("key", "")
            if (code.length != 6) {
                progress.visibility = View.GONE
                statusView.text = getString(R.string.login_error_generic)
                retryButton.visibility = View.VISIBLE
                return@requestPairingCode
            }
            progress.visibility = View.GONE
            codeView.text = formatCode(code)
            openBotButton.isEnabled = botUsername.isNotEmpty()
            statusView.text = getString(R.string.login_waiting)
            startPolling()
        }
    }

    /** Polls `auth_poll` every 2.5 s until the code is confirmed or expires. */
    private fun startPolling() {
        stopPolling()
        pollTimer = object : CountDownTimer(30 * 60 * 1000L, 2_500L) {
            override fun onTick(millisUntilFinished: Long) {
                if (busy || code.isEmpty()) return
                busy = true
                BotApi.pollPairing(code, pairingKey) { data, error ->
                    busy = false
                    if (data == null) {
                        // Transient network hiccup: keep the timer running.
                        if (error != null && error != "Not signed in") {
                            statusView.text = getString(R.string.login_waiting)
                        }
                        return@pollPairing
                    }
                    when (data.optString("status")) {
                        "ready" -> {
                            stopPolling()
                            onPaired()
                        }
                        "expired" -> {
                            stopPolling()
                            progress.visibility = View.GONE
                            statusView.text = getString(R.string.login_expired)
                            retryButton.visibility = View.VISIBLE
                        }
                        else -> statusView.text = getString(R.string.login_waiting)
                    }
                }
            }

            override fun onFinish() {
                progress.visibility = View.GONE
                statusView.text = getString(R.string.login_expired)
                retryButton.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun stopPolling() {
        pollTimer?.cancel()
        pollTimer = null
    }

    private fun onPaired() {
        progress.visibility = View.GONE
        statusView.text = getString(R.string.login_success)
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    /** Opens `https://t.me/<bot>?start=login_CODE` so the code is pre-filled. */
    private fun openTelegram() {
        if (code.isEmpty()) return
        val url = "https://t.me/$botUsername?start=login_$code"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (t: Throwable) {
            android.widget.Toast.makeText(this, R.string.login_no_telegram, android.widget.Toast.LENGTH_LONG)
                .show()
        }
    }

    /** "123456" -> "123 456" for legibility. */
    private fun formatCode(raw: String): String =
        if (raw.length == 6) raw.substring(0, 3) + " " + raw.substring(3) else raw
}
