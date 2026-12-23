package com.amir.otphub

import kotlin.math.max
import kotlin.math.min

/** Result of one Rida verification round. */
sealed class FlowResult {
    object Success : FlowResult()
    data class Fail(val reason: String) : FlowResult()
    object Stopped : FlowResult()
}

internal class FlowStoppedException : RuntimeException("stopped")

internal fun onlyDigits(s: String?): String {
    if (s == null) return ""
    val sb = StringBuilder(s.length)
    for (c in s) if (c.isDigit()) sb.append(c)
    return sb.toString()
}

/**
 * Port of the Rida Lua flow's `build_full_number`: strips an already-present
 * dial code and leading zeros from the bot number, then returns
 * `(+<dial><local>, <local>)`.
 */
internal fun buildFullNumber(number: String, dialDigits: String): Pair<String, String> {
    val dial = onlyDigits(dialDigits)
    var numDigits = onlyDigits(number)
    if (dial.isNotEmpty() && numDigits.startsWith(dial) && numDigits.length > dial.length + 5) {
        numDigits = numDigits.substring(dial.length)
    }
    while (numDigits.startsWith("0")) numDigits = numDigits.substring(1)
    return ("+$dial$numDigits") to numDigits
}

/** True when two phone strings share their full shorter tail (≥6 digits). */
internal fun digitsTailMatch(a: String, b: String): Boolean {
    val da = onlyDigits(a)
    val db = onlyDigits(b)
    if (da.isEmpty() || db.isEmpty()) return false
    val short = if (da.length <= db.length) da else db
    val long = if (da.length <= db.length) db else da
    if (short.length < 6) return da == db
    return long.endsWith(short)
}

/**
 * Native Kotlin port of the decrypted Rida Lua script
 * ("Go UP Automation", package com.ridataxi.rider).
 *
 * The control flow, screen-state detectors, selectors and logs mirror the Lua
 * script; the only substitutions are the country dial code (taken from the
 * bot country the user picked) and app primitives backed by
 * [OtpHubAccessibilityService] instead of Real Earn's Lua namespace.
 */
class RidaFlow(
    private val acc: OtpHubAccessibilityService,
    dialDigits: String,
    private val flightEnabled: Boolean,
    private val captchaAlarmEnabled: Boolean,
    private val isRunning: () -> Boolean,
    private val log: (String) -> Unit
) {

    companion object {
        const val PKG = "com.ridataxi.rider"
        private const val MAX_ATTEMPTS = 999999
        private const val LINE_RE = "\\[(\\d+),(\\d+) (\\d+)x(\\d+)]"
        private const val TIMER_RE = "(\\d\\d?):(\\d\\d)"
        private val WINDOW_RE = Regex("^\\[window \\d+] package=(.+)$")

        private val FLIGHT_TILE_TEXTS = listOf(
            "Airplane mode", "Aeroplane mode", "Flight mode",
            "Airplane Mode", "Aeroplane Mode", "Flight Mode",
            "Airplane", "Aeroplane", "Flight"
        )

        private val CLEAR_CONFIRM_TEXTS = listOf(
            "OK", "Ok", "Delete", "DELETE", "Confirm", "CONFIRM",
            "Clear data", "Clear Data", "Yes", "YES"
        )

        private val ALL_STATES = setOf("phone", "captcha", "otp_sms", "otp_wa", "otp_unknown")
        private val AFTER_BACK_STATES = setOf("phone", "captcha", "otp_sms", "otp_wa")
    }

    private data class Center(val x: Int, val y: Int, val x1: Int, val y1: Int)

    private val dial: String = onlyDigits(dialDigits)
    private val countryCode: String = "+$dial"
    private val lineRegex = Regex(LINE_RE)
    private val timerRegex = Regex(TIMER_RE)
    private val memory = HashMap<String, String>()
    private val savedLocations = HashMap<String, Pair<Int, Int>>()

    // ---------------------------------------------------------------------
    // Stop / sleep / memory helpers
    // ---------------------------------------------------------------------

    private fun checkStop() {
        if (!isRunning()) throw FlowStoppedException()
    }

    private fun sleepMs(ms: Long) {
        checkStop()
        val end = System.currentTimeMillis() + max(0L, ms)
        while (true) {
            if (!isRunning()) throw FlowStoppedException()
            val remain = end - System.currentTimeMillis()
            if (remain <= 0L) break
            try {
                Thread.sleep(min(remain, 100L))
            } catch (_: InterruptedException) {
                throw FlowStoppedException()
            }
        }
    }

    private fun sleepRandom(minMs: Long, maxMs: Long) {
        val span = max(0L, maxMs - minMs + 1)
        sleepMs(minMs + (Math.random() * span).toLong())
    }

    fun remember(key: String, value: String) {
        synchronized(memory) { memory[key] = value }
    }

    fun recall(key: String): String? = synchronized(memory) { memory[key] }

    fun forget(key: String) {
        synchronized(memory) { memory.remove(key) }
    }

    fun isClearActive(): Boolean = recall("clear_active") == "1"

    private fun saveLocation(key: String, needle: String): Boolean {
        val b = acc.getTextBounds(needle) ?: return false
        synchronized(savedLocations) { savedLocations[key] = b[0] to b[1] }
        return true
    }

    private fun hasSavedLocation(key: String): Boolean = synchronized(savedLocations) { savedLocations.containsKey(key) }

    private fun tapSavedLocation(key: String): Boolean {
        val p = synchronized(savedLocations) { savedLocations[key] } ?: return false
        return acc.tapAt(p.first, p.second)
    }

    // ---------------------------------------------------------------------
    // Filtered app screen reader
    // ---------------------------------------------------------------------

    private fun extractPkgText(raw: String, pkg: String): String {
        if (raw.isEmpty()) return ""
        val out = ArrayList<String>()
        var currentPkg: String? = null
        for (line in raw.split("\n")) {
            val m = WINDOW_RE.find(line)
            if (m != null) {
                currentPkg = m.groupValues[1]
            } else if (currentPkg != null && currentPkg == pkg) {
                out.add(line)
            }
        }
        return out.joinToString("\n")
    }

    private fun readAppText(timeoutMs: Long): String {
        return extractPkgText(acc.screenText(timeoutMs), PKG)
    }

    // ---------------------------------------------------------------------
    // Screen state detection
    // ---------------------------------------------------------------------

    private fun isCaptchaTxt(txt: String): Boolean =
        txt.contains("Please enter the characters from the image") ||
            txt.contains("Enter the characters") ||
            txt.contains("Another code") ||
            txt.contains("Play audio")

    private fun isSmsTxt(txt: String): Boolean =
        txt.contains("via SMS") || txt.contains("Check your messages")

    private fun isWaTxt(txt: String): Boolean {
        if (isSmsTxt(txt)) return false
        if (txt.contains("Check your WhatsApp")) return true
        if (txt.contains("in WhatsApp") && !txt.contains("Send in WhatsApp")) return true
        if (txt.contains("Send by SMS")) return true
        return false
    }

    private fun isPhoneTxt(txt: String): Boolean {
        if (txt.isEmpty()) return false
        if (txt.contains("Enter the 6-digit code") || isSmsTxt(txt) || isWaTxt(txt)) return false
        return txt.contains("Enter your phone number") ||
            txt.contains("We will send a confirmation code to it") ||
            (txt.contains("User Agreement") && txt.contains("Continue"))
    }

    private fun detectStateFromTxt(txt: String): String {
        if (isCaptchaTxt(txt)) return "captcha"
        if (isSmsTxt(txt)) return "otp_sms"
        if (isWaTxt(txt)) return "otp_wa"
        if (isPhoneTxt(txt)) return "phone"
        if (txt.contains("Enter the 6-digit code") || txt.contains("Resend code") || txt.contains("Didn't receive it?")) {
            return "otp_unknown"
        }
        return "other"
    }

    private fun detectScreenState(): Pair<String, String> {
        val txt = readAppText(2000)
        return detectStateFromTxt(txt) to txt
    }

    private fun waitPatientScreen(wantedStates: Collection<String>, timeoutMs: Long, tag: String): Pair<String, String> {
        val wanted = wantedStates.toSet()
        var waited = 0L
        val step = 500L
        while (waited <= timeoutMs) {
            val (state, txt) = detectScreenState()
            if (wanted.contains(state)) {
                log("[$tag] state=$state after ${waited}ms")
                return state to txt
            }
            sleepMs(step)
            waited += step
        }
        val (finalState, finalTxt) = detectScreenState()
        log("[$tag] timeout ${timeoutMs}ms | state=$finalState")
        return finalState to finalTxt
    }

    private fun lineCenter(line: String?): Center? {
        if (line == null || line.contains("hidden")) return null
        val m = lineRegex.find(line) ?: return null
        val x1 = m.groupValues[1].toInt()
        val y1 = m.groupValues[2].toInt()
        val x2 = m.groupValues[3].toInt()
        val y2 = m.groupValues[4].toInt()
        if (x2 <= x1 || y2 <= y1) return null
        return Center((x1 + x2) / 2, (y1 + y2) / 2, x1, y1)
    }

    private fun findLineCenter(txt: String?, pred: (String) -> Boolean): Center? {
        if (txt == null) return null
        for (line in txt.split("\n")) {
            if (pred(line)) {
                val c = lineCenter(line)
                if (c != null) return c
            }
        }
        return null
    }

    private fun tapLine(txt: String?, tag: String, pred: (String) -> Boolean): Boolean {
        val c = findLineCenter(txt, pred)
        if (c == null) {
            log("Node not found [$tag]")
            return false
        }
        log("Tap [$tag] at (${c.x},${c.y})")
        acc.tapAt(c.x, c.y)
        return true
    }

    // ---------------------------------------------------------------------
    // Clear data dialog helpers
    // ---------------------------------------------------------------------

    fun isClearDataDialog(txt: String?): Boolean {
        if (txt.isNullOrEmpty()) return false
        val t = txt.lowercase()
        if (t.contains("will be deleted")) return true
        if (t.contains("deleted permanently")) return true
        if (t.contains("all files, settings, accounts")) return true
        if (t.contains("databases etc")) return true
        if (t.contains("clear data?") || t.contains("clear storage?")) return true
        if (t.contains("delete app data")) return true
        if (t.contains("all data associated with this app")) return true
        if (t.contains("this application's data")) return true
        val hasCancel = t.contains("cancel")
        val hasAction = t.contains("ok") || t.contains("delete") || t.contains("confirm")
        if (hasCancel && hasAction && (t.contains("data") || t.contains("storage"))) return true
        return false
    }

    fun tapClearDialogOk(txt: String?): Boolean {
        if (txt == null) return false
        val preds = listOf<(String) -> Boolean>(
            { l ->
                val low = l.lowercase()
                (low.contains("text=\"ok\"") || low.contains("text=\"delete\"") ||
                    low.contains("text=\"confirm\"") || low.contains("text=\"yes\"")) &&
                    low.contains("clickable")
            },
            { l ->
                val low = l.lowercase()
                (low.contains("button") && (low.contains("ok") || low.contains("delete") || low.contains("confirm"))) &&
                    !low.contains("cancel")
            }
        )
        for ((i, pred) in preds.withIndex()) {
            if (tapLine(txt, "ClearDialogOK#${i + 1}", pred)) return true
        }
        for (t in CLEAR_CONFIRM_TEXTS) {
            if (acc.tapText(t, exact = true)) {
                log("Clear dialog confirm tapped exact: $t")
                return true
            }
        }
        for (t in listOf("OK", "Delete", "Confirm", "Yes")) {
            if (acc.tapTextContains(t)) {
                log("Clear dialog confirm tapped contains: $t")
                return true
            }
        }
        log("Clear dialog confirm button nahi mila")
        return false
    }

    // ---------------------------------------------------------------------
    // Flight pulse
    // ---------------------------------------------------------------------

    private fun findAndTapFlightTile(): String? {
        for (t in FLIGHT_TILE_TEXTS) {
            if (acc.existsContains(t)) {
                val b = acc.getTextBounds(t)
                if (b != null) {
                    acc.tapAt(b[0], b[1])
                    log("QS flight tile tap (bounds) '$t'")
                    saveLocation("flight_tile", t)
                    return t
                } else if (acc.tapTextContains(t)) {
                    log("QS flight tile tap (text) '$t'")
                    saveLocation("flight_tile", t)
                    return t
                }
            }
        }
        return null
    }

    private fun flightPulse(): Boolean {
        if (!flightEnabled) {
            log("Flight toggle OFF — skip")
            return false
        }
        log("Flight pulse start (current=${acc.isFlightOn()})")
        acc.openQs()
        sleepMs(1400)

        if (acc.isFlightOn()) {
            log("Flight already ON — pehle OFF")
            if (hasSavedLocation("flight_tile")) tapSavedLocation("flight_tile") else findAndTapFlightTile()
            sleepMs(1500)
        }

        var matched: String? = if (hasSavedLocation("flight_tile")) {
            tapSavedLocation("flight_tile")
            "saved_location"
        } else {
            findAndTapFlightTile()
        }
        if (matched == null) {
            acc.swipe("down", 50)
            sleepMs(800)
            matched = findAndTapFlightTile()
        }

        var w = 0L
        while (w < 4000 && !acc.isFlightOn()) {
            sleepMs(400)
            w += 400
        }
        log("Flight ON confirmed=${acc.isFlightOn()}")
        log("QS me 2s wait")
        sleepMs(2000)

        if (hasSavedLocation("flight_tile")) tapSavedLocation("flight_tile") else findAndTapFlightTile()

        w = 0L
        while (w < 4000 && acc.isFlightOn()) {
            sleepMs(400)
            w += 400
        }
        log("Flight OFF confirmed=${acc.isFlightOn()}")
        sleepMs(1200)
        log("HOME press (QS close)")
        acc.home()
        sleepMs(1200)
        log("Flight pulse done | is_flight_on=${acc.isFlightOn()}")
        return true
    }

    // ---------------------------------------------------------------------
    // Manual Clear Data
    // ---------------------------------------------------------------------

    private fun manualClearData(): Boolean {
        log("Clear data start: $PKG")
        remember("clear_active", "1")

        acc.openAppInfo(PKG)
        sleepMs(1600)

        var txt = acc.screenText(2500)
        var storageTapped = tapLine(txt, "StorageRow") { l ->
            val low = l.lowercase()
            low.contains("storage") && low.contains("clickable")
        }
        if (!storageTapped) {
            if (acc.tapTextContains("Storage")) {
                storageTapped = true
                log("Storage tap (contains)")
            } else {
                val b = acc.getTextBounds("Storage")
                if (b != null) {
                    acc.tapAt(b[0], b[1])
                    storageTapped = true
                    log("Storage tap (bounds)")
                }
            }
        }

        if (storageTapped) {
            sleepMs(1500)
            txt = acc.screenText(2500)

            var clearTapped = tapLine(txt, "ClearDataButton") { l ->
                val low = l.lowercase()
                if (low.contains("cache")) return@tapLine false
                val hasClear = low.contains("clear data") || low.contains("clear storage") || low.contains("delete data")
                hasClear && (low.contains("clickable") || low.contains("button"))
            }

            if (!clearTapped) {
                if (acc.tapText("Clear data", exact = true)) {
                    clearTapped = true
                    log("Clear data tap (exact)")
                } else if (acc.tapTextContains("Clear data")) {
                    clearTapped = true
                    log("Clear data tap (contains)")
                } else if (acc.tapText("Clear storage", exact = true)) {
                    clearTapped = true
                    log("Clear storage tap (exact)")
                } else if (acc.tapTextContains("Clear storage")) {
                    clearTapped = true
                    log("Clear storage tap (contains)")
                }
            }

            if (clearTapped) {
                sleepMs(1400)
                txt = acc.screenText(2500)
                if (isClearDataDialog(txt)) {
                    if (tapClearDialogOk(txt)) {
                        log("Clear dialog OK tapped")
                    } else {
                        log("Clear dialog OK FAIL")
                    }
                    sleepMs(1400)
                    val after = acc.screenText(2000)
                    if (isClearDataDialog(after)) {
                        log("Dialog still open — retry OK")
                        tapClearDialogOk(after)
                        sleepMs(1400)
                    }
                } else {
                    log("Clear dialog detect nahi hua")
                    if (acc.tapText("OK", exact = true)) log("Generic OK tapped")
                }
            } else {
                log("Clear data button nahi mila")
            }
        } else {
            log("Storage row nahi mila — fallback app.clear_data()")
            acc.clearData(PKG)
            sleepMs(1000)
            var waited = 0L
            while (waited < 15000) {
                val t = acc.screenText(2000)
                if (isClearDataDialog(t)) {
                    log("Fallback dialog mila — OK tap")
                    tapClearDialogOk(t)
                    sleepMs(1400)
                    break
                }
                sleepMs(1000)
                waited += 1000
            }
        }

        sleepMs(800)
        log("HOME after clear data")
        acc.home()
        sleepMs(1000)

        forget("clear_active")
        log("Clear data done")
        return true
    }

    // ---------------------------------------------------------------------
    // Phone input helpers
    // ---------------------------------------------------------------------

    private fun focusPhoneInput(appTxt: String): Boolean {
        val c = findLineCenter(appTxt) { l ->
            val low = l.lowercase()
            low.contains("edittext") && (low.contains("clickable") || low.contains("editable"))
        }
        if (c != null) {
            acc.tapAt(c.x, c.y)
            return true
        }
        if (acc.tapTextContains("00 00000000")) return true
        if (acc.tapTextContains("Enter your phone number")) return true
        if (acc.tapTextContains("phone number")) return true

        val b = acc.getTextBounds("00 00000000")
            ?: acc.getTextBounds("Enter your phone number")
            ?: acc.getTextBounds("phone number")
        if (b != null) {
            acc.tapAt(b[0], b[1])
            return true
        }
        if (acc.tapInput()) return true
        return false
    }

    private fun tapFieldClearX(appTxt: String): Boolean {
        var c = findLineCenter(appTxt) { l ->
            val low = l.lowercase()
            if (low.contains("hidden")) return@findLineCenter false
            val isX = low.contains("desc=\"clear") || low.contains("text=\"x\"") || low.contains("text=\"×\"")
            isX && low.contains("clickable")
        }
        if (c == null) {
            c = findLineCenter(appTxt) { l ->
                val lc = lineCenter(l) ?: return@findLineCenter false
                lc.x1 > 780 && lc.y1 in 650..900 && l.contains("clickable")
            }
        }
        if (c != null) {
            acc.tapAt(c.x, c.y)
            log("Clear X tapped at (${c.x},${c.y})")
            return true
        }
        return false
    }

    private fun clearPhoneInput(appTxt: String): Boolean {
        tapFieldClearX(appTxt)
        sleepRandom(250, 450)

        acc.clearField()
        sleepRandom(250, 450)

        for (i in 1..4) {
            val value = acc.fieldValue()
            val d = onlyDigits(value)
            if (d.isEmpty()) {
                log("Input empty confirm (field='$value')")
                return true
            }
            log("Input me abhi bhi digits hain ('$value') — clear retry $i")
            val freshTxt = readAppText(1500)
            tapFieldClearX(freshTxt)
            sleepRandom(200, 350)
            acc.clearField()
            sleepRandom(200, 350)
        }
        val valFinal = acc.fieldValue()
        log("Input clear final field='$valFinal'")
        return onlyDigits(valFinal).isEmpty()
    }

    private fun tapContinue(appTxt: String): Boolean {
        if (tapLine(appTxt, "ContinueButton") { l ->
                val low = l.lowercase()
                low.contains("text=\"continue\"") && low.contains("clickable")
            }
        ) {
            return true
        }
        if (acc.tapText("Continue", exact = true)) {
            log("Continue tap (exact)")
            return true
        }
        if (acc.tapTextContains("Continue")) {
            log("Continue tap (contains)")
            return true
        }
        val b = acc.getTextBounds("Continue")
        if (b != null) {
            acc.tapAt(b[0], b[1])
            log("Continue tap (bounds)")
            return true
        }
        log("Continue nahi mila — enter key")
        acc.pressKey("enter")
        return true
    }

    // ---------------------------------------------------------------------
    // WhatsApp timer & Send by SMS
    // ---------------------------------------------------------------------

    private fun parseTimerSeconds(txt: String?): Int? {
        if (txt == null) return null
        for (line in txt.split("\n")) {
            if (line.contains("Didn't receive it?")) {
                val m = timerRegex.find(line)
                if (m != null) {
                    return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
                }
                return 0
            }
        }
        val idx = txt.indexOf("Didn't receive it?")
        if (idx >= 0) {
            val sub = txt.substring(idx, min(txt.length, idx + 30))
            val m = timerRegex.find(sub)
            if (m != null) {
                return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
            }
            return 0
        }
        return null
    }

    private fun tapSendBySms(appTxt: String): Boolean {
        if (tapLine(appTxt, "SendBySMS") { l ->
                if (l.contains("hidden")) return@tapLine false
                l.contains("Send by SMS")
            }
        ) {
            return true
        }
        if (tapLine(appTxt, "ResendCode") { l ->
                if (l.contains("hidden")) return@tapLine false
                l.contains("Resend code")
            }
        ) {
            return true
        }
        if (acc.tapText("Send by SMS", exact = true)) {
            log("Send by SMS tap (exact)")
            return true
        }
        if (acc.tapTextContains("Send by SMS")) {
            log("Send by SMS tap (contains)")
            return true
        }
        var b = acc.getTextBounds("Send by SMS")
        if (b != null) {
            acc.tapAt(b[0], b[1])
            log("Send by SMS tap (bounds)")
            return true
        }
        if (acc.tapText("Resend code", exact = true)) {
            log("Resend code tap (exact)")
            return true
        }
        if (acc.tapTextContains("Resend code")) {
            log("Resend code tap (contains)")
            return true
        }
        b = acc.getTextBounds("Resend code")
        if (b != null) {
            acc.tapAt(b[0], b[1])
            log("Resend code tap (bounds)")
            return true
        }
        log("Send by SMS / Resend code nahi mila")
        return false
    }

    private fun handleWhatsappTimerAndSend(): Boolean {
        log("WhatsApp screen — timer wait & Send by SMS")
        var totalWaited = 0L
        val maxTotal = 90000L
        var sendTries = 0

        while (totalWaited < maxTotal) {
            val appTxt = readAppText(2000)
            if (isSmsTxt(appTxt)) {
                log("SMS screen confirm ho gayi (via SMS / Check your messages)")
                return true
            }
            val remain = parseTimerSeconds(appTxt)
            if (remain != null) {
                if (remain > 1) {
                    log("WhatsApp timer=${remain}s")
                    sleepMs(1000)
                    totalWaited += 1000
                } else {
                    log("Timer khatam (${remain}s) — Send by SMS tap")
                    sleepMs(700)
                    sendTries++
                    val ok = tapSendBySms(appTxt)
                    log("Send by SMS tap try $sendTries result=$ok")
                    sleepMs(1500)
                    totalWaited += 2200

                    val afterTxt = readAppText(2000)
                    if (isSmsTxt(afterTxt)) {
                        log("Send by SMS successful — SMS screen aa gayi")
                        return true
                    }
                }
            } else {
                if (appTxt.contains("Send by SMS") || appTxt.contains("Resend code")) {
                    log("No timer text found but Send by SMS maujood — tap")
                    sendTries++
                    val ok = tapSendBySms(appTxt)
                    log("Send by SMS tap try $sendTries result=$ok")
                    sleepMs(1500)
                    totalWaited += 1700
                    val afterTxt = readAppText(2000)
                    if (isSmsTxt(afterTxt)) {
                        log("Send by SMS successful — SMS screen aa gayi")
                        return true
                    }
                } else {
                    log("WhatsApp screen par Send by SMS / timer nahi mila — wait")
                    sleepMs(1200)
                    totalWaited += 1200
                }
            }
        }
        log("WhatsApp timer/Send by SMS timeout (${maxTotal}ms)")
        return false
    }

    private fun triggerCaptchaAlarm() {
        if (captchaAlarmEnabled) {
            log("CAPTCHA ALARM ON — alarm baja rahe hain")
            log("Captcha alert ON (human solve needed)")
            CaptchaAlert.start(acc)
        } else {
            log("Captcha alarm toggle OFF — skip")
        }
    }

    // ---------------------------------------------------------------------
    // Main flow
    // ---------------------------------------------------------------------

    fun flow(number: String): FlowResult {
        return try {
            runFlow(number)
        } catch (_: FlowStoppedException) {
            FlowResult.Stopped
        } catch (t: Throwable) {
            FlowResult.Fail("error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun runFlow(number: String): FlowResult {
        if (number.isEmpty()) return FlowResult.Fail("no number received")

        val (fullNum, localDigits) = buildFullNumber(number, dial)
        log("=== Flow start | $fullNum ===")

        val fg = acc.foregroundPackage()
        val (preState, _) = detectScreenState()
        log("Pre-check fg=$fg state=$preState")

        if (!(fg == PKG && (preState == "phone" || preState == "captcha" ||
                preState == "otp_sms" || preState == "otp_wa" || preState == "otp_unknown"))
        ) {
            log("Launching app")
            acc.launch(PKG)
            val launchState = waitPatientScreen(ALL_STATES, 15000, "LAUNCH").first
            log("Launch state=$launchState")
            sleepMs(1000)
        }

        var captchaCount = 0

        for (attempt in 1..MAX_ATTEMPTS) {
            checkStop()
            var (state, appTxt) = detectScreenState()
            if (state == "other") {
                val r = waitPatientScreen(ALL_STATES, 15000, "WAIT")
                state = r.first
                appTxt = r.second
            }
            log("Attempt $attempt state=$state")

            when (state) {
                "captcha" -> {
                    log("CAPTCHA detected | count=$captchaCount")
                    if (captchaCount > 0) triggerCaptchaAlarm()
                    captchaCount++

                    flightPulse()
                    manualClearData()

                    log("Relaunching")
                    acc.launch(PKG)
                    val relState = waitPatientScreen(ALL_STATES, 15000, "RELAUNCH").first
                    log("Relaunch state=$relState")
                    sleepMs(1000)
                }

                "otp_sms" -> {
                    log("SMS screen — Back")
                    sleepRandom(600, 1000)
                    acc.back()
                    sleepRandom(1000, 1500)
                    waitPatientScreen(AFTER_BACK_STATES, 10000, "AFTER_SMS_BACK")
                    CaptchaAlert.stop()
                    return FlowResult.Success
                }

                "otp_wa" -> {
                    val sentOk = handleWhatsappTimerAndSend()
                    if (sentOk) {
                        log("Send by SMS done — Back kar rahe hain")
                        sleepRandom(800, 1200)
                        acc.back()
                        sleepRandom(1000, 1500)
                        waitPatientScreen(AFTER_BACK_STATES, 10000, "AFTER_WA_BACK")
                        CaptchaAlert.stop()
                        return FlowResult.Success
                    } else {
                        log("Send by SMS confirm nahi hua — retry cycle me rahenge")
                        sleepMs(1500)
                    }
                }

                "otp_unknown" -> {
                    log("OTP unknown — recheck")
                    sleepMs(1000)
                    val (s2, _) = detectScreenState()
                    log("Recheck state=$s2")
                    if (s2 == "otp_sms") {
                        acc.back()
                        sleepRandom(1200, 1800)
                        CaptchaAlert.stop()
                        return FlowResult.Success
                    } else if (s2 == "otp_wa") {
                        val sentOk = handleWhatsappTimerAndSend()
                        if (sentOk) {
                            sleepRandom(800, 1200)
                            acc.back()
                            sleepRandom(1200, 1800)
                            CaptchaAlert.stop()
                            return FlowResult.Success
                        }
                    } else {
                        log("OTP unknown still — wait")
                        sleepMs(1200)
                    }
                }

                "phone" -> {
                    log("Phone screen")

                    var typedOk = false
                    for (t in 1..3) {
                        val curTxt = readAppText(2000)
                        val focused = focusPhoneInput(curTxt)
                        log("Type try $t focus=$focused")
                        sleepRandom(300, 600)

                        clearPhoneInput(readAppText(1500))
                        acc.typeFocused(fullNum)
                        sleepRandom(600, 900)

                        val value = acc.fieldValue()
                        val scr = readAppText(1500)
                        val valDigits = onlyDigits(value)
                        val scrDigits = onlyDigits(scr)

                        var tail = localDigits
                        if (tail.length > 7) tail = tail.takeLast(6)

                        if (tail.isNotEmpty() && (valDigits.contains(tail) || scrDigits.contains(tail))) {
                            typedOk = true
                            log("Number verified | field='$value'")
                            break
                        } else {
                            log("Verify fail (field='$value') — retry")
                            sleepRandom(400, 700)
                        }
                    }

                    if (typedOk) {
                        log("Continue tap")
                        tapContinue(readAppText(1500))

                        var waitStart = 0L
                        var nextState: String? = null
                        val maxContinueWait = 20000L
                        val step = 700L
                        while (waitStart < maxContinueWait) {
                            sleepMs(step)
                            waitStart += step
                            val st = detectScreenState().first
                            if (st == "captcha" || st == "otp_sms" || st == "otp_wa" || st == "otp_unknown") {
                                nextState = st
                                log("Next screen=$st (${waitStart}ms)")
                                break
                            }
                        }

                        if (nextState != null) {
                            sleepMs(1000)
                        } else {
                            log("Continue 20s me change nahi — retry Continue")
                            tapContinue(readAppText(1500))
                            val retryState = waitPatientScreen(ALL_STATES, 10000, "CONTINUE_RETRY").first
                            log("Retry state=$retryState")
                            sleepMs(1000)
                        }
                    } else {
                        log("Number verify fail 3 tries — loop continue")
                        sleepMs(1200)
                    }
                }

                else -> {
                    log("Unknown state — wait 2s")
                    sleepMs(2000)
                }
            }
        }

        return FlowResult.Fail("unlimited loop ended unexpectedly")
    }
}
