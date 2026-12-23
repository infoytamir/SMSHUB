package com.amir.otphub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/** Configuration passed from the automation screen to the service. */
data class RidaConfig(
    val service: String,
    val countryKey: String,
    val countryName: String,
    val countryIso: String,
    val dialDigits: String,
    val prefix: String,
    val flightEnabled: Boolean,
    val captchaAlarmEnabled: Boolean
) {
    companion object {
        fun fromIntent(intent: Intent?): RidaConfig? {
            if (intent == null) return null
            val service = intent.getStringExtra(RidaAutomationService.EXTRA_SERVICE).orEmpty().trim()
            val country = intent.getStringExtra(RidaAutomationService.EXTRA_COUNTRY).orEmpty().trim()
            val dial = onlyDigits(intent.getStringExtra(RidaAutomationService.EXTRA_DIAL))
            if (service.isEmpty() || country.isEmpty() || dial.isEmpty()) return null
            return RidaConfig(
                service = service,
                countryKey = country,
                countryName = intent.getStringExtra(RidaAutomationService.EXTRA_COUNTRY_NAME).orEmpty().trim(),
                countryIso = intent.getStringExtra(RidaAutomationService.EXTRA_COUNTRY_ISO).orEmpty().trim(),
                dialDigits = dial,
                prefix = onlyDigits(intent.getStringExtra(RidaAutomationService.EXTRA_PREFIX)),
                flightEnabled = intent.getBooleanExtra(RidaAutomationService.EXTRA_FLIGHT, true),
                captchaAlarmEnabled = intent.getBooleanExtra(RidaAutomationService.EXTRA_ALARM, true)
            )
        }
    }
}

/**
 * Foreground service that drives the non-stop Rida automation:
 *
 *   bot assign -> Rida flow (port of the Lua script) -> wait for OTP event ->
 *   bot change -> repeat
 *
 * Numbers and OTPs come from the user's OTP HUB bot session; the Rida app
 * (`com.ridataxi.rider`) is automated through [OtpHubAccessibilityService].
 */
class RidaAutomationService : Service() {

    @Volatile private var active = false
    @Volatile private var stopRequested = false
    @Volatile private var worker: Thread? = null
    private var wakePartial: PowerManager.WakeLock? = null
    private var wakeScreen: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRequested = true
                active = false
                CaptchaAlert.stop()
                if (worker == null) {
                    AutomationState.running = false
                    AutomationState.stage = "Stopped"
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    AutomationState.stage = "Ruk raha hai…"
                    updateNotification("Ruk raha hai…")
                }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (worker != null) return START_NOT_STICKY
                val cfg = RidaConfig.fromIntent(intent)
                if (cfg == null) {
                    AutomationState.running = false
                    stopSelf()
                    return START_NOT_STICKY
                }
                stopRequested = false
                active = true
                val countryLabel = cfg.countryName.ifBlank { cfg.countryKey }
                AutomationState.resetFor(cfg.service, countryLabel, cfg.dialDigits)
                AutomationState.log(
                    "Automation start: ${cfg.service} · $countryLabel (+${cfg.dialDigits})" +
                        if (cfg.prefix.isNotBlank()) " · prefix=${cfg.prefix}" else ""
                )
                val notification = buildNotification("${cfg.service} · shuru ho raha hai…")
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                } catch (t: Throwable) {
                    AutomationState.log("Foreground service start fail: ${t.message ?: t.javaClass.simpleName}")
                    AutomationState.running = false
                    AutomationState.lastError = "Foreground service start fail"
                    active = false
                    stopSelf()
                    return START_NOT_STICKY
                }
                acquireLocks()
                val thread = Thread({ runAutomation(cfg) }, "rida-automation")
                worker = thread
                thread.start()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        active = false
        CaptchaAlert.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        releaseLocks()
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // Main worker
    // ---------------------------------------------------------------------

    private fun runAutomation(cfg: RidaConfig) {
        var finished = false
        var currentNumber: ActiveNumber? = null
        var watcher: Thread? = null

        fun cleanup() {
            if (finished) return
            finished = true
            active = false
            CaptchaAlert.stop()
            try {
                watcher?.interrupt()
            } catch (_: Throwable) {
            }
            val num = currentNumber?.number.orEmpty()
            if (num.isNotEmpty() && BotSession.token().isNotEmpty()) {
                try {
                    BotApi.callBlocking("release", JSONObject().put("number", num))
                    AutomationState.log("Number stock me wapas release ho gaya")
                } catch (t: Throwable) {
                    AutomationState.log("Release fail: ${t.message ?: t.javaClass.simpleName}")
                }
            }
            AutomationState.running = false
            AutomationState.currentNumber = ""
            AutomationState.stage = if (AutomationState.lastError.isNotBlank()) {
                AutomationState.lastError
            } else {
                "Stopped"
            }
            AutomationState.log("Automation band ho gayi")
            worker = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            releaseLocks()
            stopSelf()
        }

        try {
            var waited = 0
            while (active && OtpHubAccessibilityService.instance == null && waited < 15000) {
                if (!sleepWhileActive(250)) break
                waited += 250
            }
            if (!active) return
            val acc = OtpHubAccessibilityService.instance
            if (acc == null) {
                AutomationState.lastError = "Accessibility service ON nahi hai"
                AutomationState.stage = "Accessibility OFF"
                AutomationState.log("Accessibility service ON nahi hai — Settings > Accessibility me OTP HUB Automation enable karein")
                return
            }

            val flow = RidaFlow(
                acc = acc,
                dialDigits = cfg.dialDigits,
                flightEnabled = cfg.flightEnabled,
                captchaAlarmEnabled = cfg.captchaAlarmEnabled,
                isRunning = { active && OtpHubAccessibilityService.isConnected() },
                log = { msg -> AutomationState.log(msg) }
            )
            watcher = Thread({ runWatcher(acc, flow) }, "rida-bg-watcher").apply {
                isDaemon = true
                start()
            }

            var useAssign = true
            while (active) {
                AutomationState.stage =
                    if (useAssign) "Bot se number assign ho raha hai…" else "Agla number change ho raha hai…"
                updateNotification(AutomationState.stage)

                var json: JSONObject? = null
                var apiError: String? = null
                try {
                    json = if (useAssign) {
                        val p = JSONObject()
                            .put("service", cfg.service)
                            .put("country", cfg.countryKey)
                            .put("qty", 1)
                        if (cfg.prefix.isNotBlank()) p.put("prefix", cfg.prefix)
                        BotApi.callBlocking("assign", p)
                    } else {
                        val p = JSONObject()
                        if (cfg.prefix.isNotBlank()) p.put("prefix", cfg.prefix)
                        BotApi.callBlocking("change", p)
                    }
                } catch (e: BotApi.ApiException) {
                    apiError = e.apiError
                } catch (t: Throwable) {
                    apiError = t.message ?: t.javaClass.simpleName
                }
                if (!active) break
                if (json == null) {
                    val msg = apiError ?: "Request failed"
                    if (!useAssign && msg.contains("no active numbers", ignoreCase = true)) {
                        useAssign = true
                        continue
                    }
                    AutomationState.failures++
                    AutomationState.log(if (useAssign) "Assign error: $msg" else "Change error: $msg")
                    AutomationState.stage = when {
                        msg.contains("out of stock", true) -> "Stock khali hai — retry"
                        msg.contains("No numbers", true) -> "Is prefix par number nahi — retry"
                        msg.contains("Not signed in", true) || msg.contains("session expired", true) ->
                            "Login expired — dobara sign in karein"
                        msg.contains("maintenance", true) -> "Bot maintenance me hai"
                        msg.contains("locked", true) -> "Country locked hai"
                        else -> "Bot error — retry"
                    }
                    updateNotification("${cfg.service} · $msg")
                    if (msg.contains("Not signed in", true) || msg.contains("session expired", true)) {
                        AutomationState.lastError = "Login expired — dobara sign in karein"
                        break
                    }
                    if (!sleepWhileActive(5000)) break
                    continue
                }

                val numbers = parseNumbers(json.optJSONArray("numbers"))
                val num = numbers.firstOrNull { it.number.isNotBlank() }
                if (num == null) {
                    AutomationState.log("Bot ne number nahi diya — retry")
                    if (!sleepWhileActive(3000)) break
                    continue
                }
                useAssign = false
                currentNumber = num
                AutomationState.currentNumber = num.number
                val (fullDisplay, _) = buildFullNumber(num.number, cfg.dialDigits)
                AutomationState.stage = "Rida app chal raha hai…"
                updateNotification("${cfg.service} · $fullDisplay")
                AutomationState.log("Number mila: $fullDisplay")

                val flowStartedAt = System.currentTimeMillis() / 1000.0 - 2.0
                val result = flow.flow(num.number)
                if (!active) break
                when (result) {
                    is FlowResult.Success -> {
                        AutomationState.numbersDone++
                        AutomationState.stage = "OTP ka intezaar…"
                        updateNotification("${cfg.service} · OTP wait ($fullDisplay)")
                        AutomationState.log("OTP screen confirm — ab bot par OTP ka wait")
                        val otp = waitForOtp(cfg, num, flowStartedAt)
                        if (otp != null) {
                            AutomationState.otpsReceived++
                            AutomationState.log("OTP mil gaya: ${otp.otp} · ${otp.number}")
                            updateNotification("${cfg.service} · OTP: ${otp.otp}")
                        } else if (active) {
                            AutomationState.log("OTP timeout — agla number le rahe hain")
                        }
                        if (!sleepWhileActive(1200)) break
                    }
                    is FlowResult.Fail -> {
                        AutomationState.failures++
                        AutomationState.stage = "Flow fail: ${result.reason}"
                        AutomationState.log("Flow fail: ${result.reason}")
                        updateNotification("${cfg.service} · retry")
                        if (!sleepWhileActive(1500)) break
                    }
                    FlowResult.Stopped -> {
                        if (active && !OtpHubAccessibilityService.isConnected()) {
                            AutomationState.lastError = "Accessibility service OFF ho gayi"
                            AutomationState.log("Accessibility service OFF ho gayi — automation rok rahe hain")
                        }
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            AutomationState.log("Automation error: ${t.message ?: t.javaClass.simpleName}")
            AutomationState.lastError = t.message ?: "error"
        } finally {
            active = false
            cleanup()
        }
    }

    /** Mirrors the Lua script's `background()` watcher loop. */
    private fun runWatcher(acc: OtpHubAccessibilityService, flow: RidaFlow) {
        while (active) {
            try {
                var handled = false
                if (!flow.isClearActive()) {
                    val txt = acc.screenText(1000)
                    if (flow.isClearDataDialog(txt)) {
                        AutomationState.log("BG: clear data dialog — OK tap")
                        flow.tapClearDialogOk(txt)
                        handled = true
                    }
                }
                if (!handled) {
                    when {
                        acc.existsExact("Allow") -> acc.tapText("Allow", exact = true)
                        acc.existsExact("While using the app") -> acc.tapText("While using the app", exact = true)
                        acc.existsExact("Only this time") -> acc.tapText("Only this time", exact = true)
                        acc.existsExact("Not now") -> acc.tapText("Not now", exact = true)
                        acc.existsExact("Not Now") -> acc.tapText("Not Now", exact = true)
                    }
                }
                Thread.sleep(800)
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                if (!active) break
                try {
                    Thread.sleep(800)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun waitForOtp(cfg: RidaConfig, number: ActiveNumber, sinceSec: Double): OtpEvent? {
        val (_, local) = buildFullNumber(number.number, cfg.dialDigits)
        val fullDigits = onlyDigits(cfg.dialDigits) + local
        val deadline = System.currentTimeMillis() + OTP_WAIT_MS
        while (active && System.currentTimeMillis() < deadline) {
            if (!sleepWhileActive(2500)) return null
            if (!active) return null
            try {
                val catV = getSharedPreferences(PortalConfig.PREFS, Context.MODE_PRIVATE)
                    .getInt("cat_v", 0)
                val st = BotApi.callBlocking("state", JSONObject().put("cat_v", catV).put("page", 0))
                val events = st.optJSONArray("events") ?: continue
                for (i in 0 until events.length()) {
                    val ev = events.optJSONObject(i) ?: continue
                    if (ev.optString("otp", "").isBlank()) continue
                    val evNum = ev.optString("number", "")
                    if (!digitsTailMatch(evNum, number.number) && !digitsTailMatch(evNum, fullDigits)) continue
                    var ts = ev.optDouble("ts", 0.0)
                    if (ts > 100_000_000_000.0) ts /= 1000.0
                    if (ts + 10.0 < sinceSec) continue
                    return OtpEvent.parse(ev)
                }
            } catch (_: BotApi.ApiException) {
                if (!active) return null
            } catch (_: Throwable) {
                if (!active) return null
            }
        }
        return null
    }

    private fun sleepWhileActive(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (!active) return false
            try {
                Thread.sleep(min(100L, (end - System.currentTimeMillis()).coerceAtLeast(1L)))
            } catch (_: InterruptedException) {
                return false
            }
        }
        return active
    }

    private fun parseNumbers(arr: JSONArray?): List<ActiveNumber> {
        if (arr == null) return emptyList()
        val out = ArrayList<ActiveNumber>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(ActiveNumber.parse(o))
        }
        return out
    }

    // ---------------------------------------------------------------------
    // Foreground notification + wake locks
    // ---------------------------------------------------------------------

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "OTP HUB Automation",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Rida auto OTP automation ka status"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        ensureChannel()
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            20,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, RidaAutomationService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this,
            21,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_dark)
            .setContentTitle("OTP HUB Automation · Rida")
            .setContentText(text)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Throwable) {
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val partial = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OTPHub::AutoWakeLock")
            partial.setReferenceCounted(false)
            partial.acquire(LOCK_TIMEOUT_MS)
            wakePartial = partial
            @Suppress("DEPRECATION")
            val screen = pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "OTPHub::ScreenLock"
            )
            screen.setReferenceCounted(false)
            screen.acquire(LOCK_TIMEOUT_MS)
            wakeScreen = screen
        } catch (_: Throwable) {
        }
    }

    private fun releaseLocks() {
        try {
            wakeScreen?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }
        wakeScreen = null
        try {
            wakePartial?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }
        wakePartial = null
    }

    companion object {
        const val ACTION_START = "com.amir.otphub.action.START_RIDA_AUTOMATION"
        const val ACTION_STOP = "com.amir.otphub.action.STOP_RIDA_AUTOMATION"
        const val NOTIFICATION_ID = 1002
        const val CHANNEL_ID = "otphub_automation"

        const val EXTRA_SERVICE = "service"
        const val EXTRA_COUNTRY = "country"
        const val EXTRA_COUNTRY_NAME = "country_name"
        const val EXTRA_COUNTRY_ISO = "country_iso"
        const val EXTRA_DIAL = "dial"
        const val EXTRA_PREFIX = "prefix"
        const val EXTRA_FLIGHT = "flight"
        const val EXTRA_ALARM = "alarm"

        private const val OTP_WAIT_MS = 75_000L
        private const val LOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context, cfg: RidaConfig) {
            val intent = Intent(context, RidaAutomationService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SERVICE, cfg.service)
                putExtra(EXTRA_COUNTRY, cfg.countryKey)
                putExtra(EXTRA_COUNTRY_NAME, cfg.countryName)
                putExtra(EXTRA_COUNTRY_ISO, cfg.countryIso)
                putExtra(EXTRA_DIAL, cfg.dialDigits)
                putExtra(EXTRA_PREFIX, cfg.prefix)
                putExtra(EXTRA_FLIGHT, cfg.flightEnabled)
                putExtra(EXTRA_ALARM, cfg.captchaAlarmEnabled)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, RidaAutomationService::class.java).apply { action = ACTION_STOP }
                context.startService(intent)
            } catch (_: Throwable) {
                try {
                    context.stopService(Intent(context, RidaAutomationService::class.java))
                } catch (_: Throwable) {
                }
            }
        }
    }
}
