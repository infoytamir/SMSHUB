package com.amir.otphub

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Accessibility service used by the Rida automation flow.
 *
 * Mirrors the small `app.*` primitive set the original Real Earn Lua scripts
 * relied on (screen_text dump, text bounds, taps/swipes via gestures, direct
 * text entry into the focused field, app launch, quick-settings and app-info
 * shortcuts). The dump format is intentionally identical to Real Earn's
 * `AppNamespace.screen_text` so the ported Rida state detectors see the same
 * lines the Lua script expected.
 */
class OtpHubAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // Window / node helpers
    // ---------------------------------------------------------------------

    /**
     * Roots of every interactive window (plus the active root when its window
     * was not listed). Real Earn dumped the first window root + active root;
     * using all windows keeps system dialogs (permission / clear-data) visible
     * to both `screen_text` and the background watcher.
     */
    private fun allRoots(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(4)
        try {
            val ws = windows
            if (ws != null) {
                for (w in ws) {
                    val r = try {
                        w.root
                    } catch (_: Throwable) {
                        null
                    }
                    if (r != null) out.add(r)
                }
            }
        } catch (_: Throwable) {
        }
        try {
            val active = rootInActiveWindow
            if (active != null && out.none { it.windowId == active.windowId }) out.add(active)
        } catch (_: Throwable) {
        }
        return out
    }

    private fun shortAfter(value: String, delimiter: Char): String {
        val i = value.lastIndexOf(delimiter)
        return if (i < 0) value else value.substring(i + 1)
    }

    private fun trimWs(cs: CharSequence): String {
        var start = 0
        var end = cs.length
        while (start < end) {
            val c = cs[start]
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) start++ else break
        }
        while (end > start) {
            val c = cs[end - 1]
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) end-- else break
        }
        return cs.subSequence(start, end).toString()
    }

    private fun safeText(n: AccessibilityNodeInfo): String =
        try {
            n.text?.let { trimWs(it) } ?: ""
        } catch (_: Throwable) {
            ""
        }

    private fun safeDesc(n: AccessibilityNodeInfo): String =
        try {
            n.contentDescription?.let { trimWs(it) } ?: ""
        } catch (_: Throwable) {
            ""
        }

    private fun safeVisible(n: AccessibilityNodeInfo): Boolean =
        try {
            n.isVisibleToUser
        } catch (_: Throwable) {
            false
        }

    private fun safeEditable(n: AccessibilityNodeInfo): Boolean =
        try {
            n.isEditable
        } catch (_: Throwable) {
            false
        }

    private fun safeClickable(n: AccessibilityNodeInfo): Boolean =
        try {
            n.isClickable
        } catch (_: Throwable) {
            false
        }

    private fun boundsOf(n: AccessibilityNodeInfo): Rect {
        val r = Rect()
        try {
            n.getBoundsInScreen(r)
        } catch (_: Throwable) {
        }
        return r
    }

    private fun bfs(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        while (q.isNotEmpty()) {
            val n = q.removeFirst()
            if (visit(n)) return n
            val count = try {
                n.childCount
            } catch (_: Throwable) {
                0
            }
            for (i in 0 until count) {
                val c = try {
                    n.getChild(i)
                } catch (_: Throwable) {
                    null
                }
                if (c != null) q.add(c)
            }
        }
        return null
    }

    // ---------------------------------------------------------------------
    // screen_text
    // ---------------------------------------------------------------------

    /**
     * Dumps all windows in the same line format as Real Earn's `screen_text`:
     *
     * `[window N] package=<pkg>`
     * `  <SimpleClass> [id=<shortid>] [text="..."] [desc="..."] [l,t rxB] [flags]`
     */
    fun screenDump(): String {
        val roots = allRoots()
        if (roots.isEmpty()) return ""
        val sb = StringBuilder()
        var windowIndex = 0
        var nodeCount = 0
        for (root in roots) {
            val pkg = try {
                root.packageName?.toString() ?: "?"
            } catch (_: Throwable) {
                "?"
            }
            sb.append("[window ").append(windowIndex).append("] package=").append(pkg).append('\n')
            val q = ArrayDeque<AccessibilityNodeInfo>()
            q.add(root)
            while (q.isNotEmpty()) {
                val n = q.removeFirst()
                nodeCount++
                val cls = try {
                    n.className?.toString() ?: ""
                } catch (_: Throwable) {
                    ""
                }
                val idFull = try {
                    n.viewIdResourceName
                } catch (_: Throwable) {
                    null
                }
                val id = if (idFull != null) shortAfter(idFull, '/') else ""
                val txt = safeText(n)
                val desc = safeDesc(n)
                val rect = boundsOf(n)
                val flags = StringBuilder()
                try {
                    if (n.isClickable) flags.append(" clickable")
                    if (n.isEditable) flags.append(" editable")
                    if (n.isScrollable) flags.append(" scrollable")
                    if (!n.isVisibleToUser) flags.append(" hidden")
                } catch (_: Throwable) {
                }
                if (txt.isNotEmpty() || desc.isNotEmpty() || id.isNotEmpty()) {
                    sb.append("  ").append(shortAfter(cls, '.'))
                    if (id.isNotEmpty()) sb.append(" id=").append(id)
                    if (txt.isNotEmpty()) sb.append(" text=\"").append(txt).append('"')
                    if (desc.isNotEmpty() && desc != txt) sb.append(" desc=\"").append(desc).append('"')
                    sb.append(" [").append(rect.left).append(',').append(rect.top).append(' ')
                        .append(rect.right).append('x').append(rect.bottom).append(']')
                    if (flags.isNotEmpty()) sb.append(flags)
                    sb.append('\n')
                }
                val count = try {
                    n.childCount
                } catch (_: Throwable) {
                    0
                }
                for (i in 0 until count) {
                    val c = try {
                        n.getChild(i)
                    } catch (_: Throwable) {
                        null
                    }
                    if (c != null) q.add(c)
                }
            }
            windowIndex++
        }
        return if (nodeCount == 0) "" else sb.toString()
    }

    /** Polls [screenDump] every 300ms until it has content or [timeoutMs] passes. */
    fun screenText(timeoutMs: Long): String {
        val t = if (timeoutMs < 0) 0L else timeoutMs
        val deadline = System.currentTimeMillis() + t
        while (true) {
            val dump = screenDump()
            if (dump.isNotEmpty()) return dump
            if (System.currentTimeMillis() >= deadline) return ""
            try {
                Thread.sleep(300)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return ""
            }
        }
    }

    // ---------------------------------------------------------------------
    // Node lookup + clicking
    // ---------------------------------------------------------------------

    /** Exact (trimmed, case-insensitive) text match, like Real Earn's H.m. */
    fun findNodeExact(text: String): AccessibilityNodeInfo? {
        for (root in allRoots()) {
            val found = bfs(root) { n -> safeText(n).equals(text, ignoreCase = true) }
            if (found != null) return found
        }
        return null
    }

    /** Case-insensitive substring match over text/desc, like Real Earn's H.p. */
    fun findNodeContains(text: String): AccessibilityNodeInfo? {
        val needle = text.lowercase()
        if (needle.isEmpty()) return null
        for (root in allRoots()) {
            val found = bfs(root) { n ->
                val rawText = try {
                    n.text?.toString()?.lowercase() ?: ""
                } catch (_: Throwable) {
                    ""
                }
                val rawDesc = try {
                    n.contentDescription?.toString()?.lowercase() ?: ""
                } catch (_: Throwable) {
                    ""
                }
                rawText.contains(needle) || rawDesc.contains(needle)
            }
            if (found != null) return found
        }
        return null
    }

    fun existsExact(text: String): Boolean = findNodeExact(text) != null

    fun existsContains(text: String): Boolean = findNodeContains(text) != null

    private fun clickNodeRobust(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val rect = boundsOf(node)
        if (rect.width() > 0 && tapAt(rect.centerX(), rect.centerY())) return true
        if (safeClickable(node)) {
            try {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            } catch (_: Throwable) {
            }
        }
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (safeClickable(cur)) break
            cur = try {
                cur.parent
            } catch (_: Throwable) {
                null
            }
            depth++
        }
        return try {
            cur != null && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Throwable) {
            false
        }
    }

    fun tapText(needle: String, exact: Boolean): Boolean {
        val node = if (exact) findNodeExact(needle) else findNodeContains(needle)
        return clickNodeRobust(node)
    }

    fun tapTextContains(needle: String): Boolean = tapText(needle, false)

    /** Center of the first node containing [needle], or null when unavailable. */
    fun getTextBounds(needle: String): IntArray? {
        val node = findNodeContains(needle) ?: return null
        val rect = boundsOf(node)
        if (rect.width() <= 0) return null
        return intArrayOf(rect.centerX(), rect.centerY())
    }

    // ---------------------------------------------------------------------
    // Input field helpers
    // ---------------------------------------------------------------------

    fun findEditText(): AccessibilityNodeInfo? {
        val roots = allRoots()
        for (root in roots) {
            val found = bfs(root) { n ->
                safeEditable(n) && safeVisible(n) && try {
                    n.isFocused
                } catch (_: Throwable) {
                    false
                }
            }
            if (found != null) return found
        }
        for (root in roots) {
            val found = bfs(root) { n -> safeEditable(n) && safeVisible(n) }
            if (found != null) return found
        }
        return null
    }

    fun clearField(): Boolean {
        val node = findEditText() ?: return false
        return try {
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Throwable) {
            false
        }
    }

    fun typeFocused(text: String): Boolean {
        val node = findEditText() ?: return false
        return try {
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Throwable) {
            false
        }
    }

    fun fieldValue(): String {
        val node = findEditText() ?: return ""
        return try {
            node.text?.toString() ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    fun tapInput(): Boolean {
        val node = findEditText() ?: return false
        val rect = boundsOf(node)
        return tapAt(rect.centerX(), rect.centerY())
    }

    // ---------------------------------------------------------------------
    // Gestures / global actions / app control
    // ---------------------------------------------------------------------

    fun tapAt(x: Int, y: Int): Boolean {
        return try {
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            dispatchPath(path, 60L)
        } catch (_: Throwable) {
            false
        }
    }

    private fun dispatchPath(path: Path, durationMs: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val latch = CountDownLatch(1)
        val ok = booleanArrayOf(false)
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                ok[0] = true
                latch.countDown()
            }

            override fun onCancelled(g: GestureDescription?) {
                ok[0] = false
                latch.countDown()
            }
        }, null)
        if (!dispatched) return false
        latch.await(2, TimeUnit.SECONDS)
        return ok[0]
    }

    fun swipe(direction: String, percent: Int): Boolean {
        return try {
            val root = allRoots().firstOrNull() ?: return false
            val rect = boundsOf(root)
            val cx = rect.centerX().toFloat()
            val h = rect.height().toFloat()
            val (fromY, toY) = when (direction.lowercase()) {
                "up" -> (h * 0.7f) to (h * 0.3f)
                "down" -> (h * 0.3f) to (h * 0.7f)
                else -> return false
            }
            val path = Path().apply {
                moveTo(cx, fromY)
                lineTo(cx, toY)
            }
            dispatchPath(path, 400L)
        } catch (_: Throwable) {
            false
        }
    }

    fun pressKey(key: String): Boolean {
        return when (key.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "enter" -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    val node = findEditText()
                    try {
                        node != null && node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    } catch (_: Throwable) {
                        false
                    }
                } else {
                    false
                }
            }
            else -> false
        }
    }

    fun back(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_BACK)
    } catch (_: Throwable) {
        false
    }

    fun home(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_HOME)
    } catch (_: Throwable) {
        false
    }

    fun openQs(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    } catch (_: Throwable) {
        false
    }

    fun isFlightOn(): Boolean = try {
        Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
    } catch (_: Throwable) {
        false
    }

    fun launch(pkg: String): Boolean {
        return try {
            val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            startActivity(intent)
            try {
                Thread.sleep(1000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun foregroundPackage(): String = try {
        rootInActiveWindow?.packageName?.toString() ?: ""
    } catch (_: Throwable) {
        ""
    }

    fun openAppInfo(pkg: String): Boolean {
        return try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", pkg, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Without Shizuku/root we cannot wipe another app's data silently; the
     * script's primary path drives the Settings UI itself. As a last-resort
     * fallback, open the app-info page where Clear data lives.
     */
    fun clearData(pkg: String): Boolean {
        openAppInfo(pkg)
        return false
    }

    companion object {
        @Volatile
        var instance: OtpHubAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}

/**
 * Captcha alert: looping alarm ringtone + vibration, like Real Earn's
 * `alert_user("captcha")`, self-stopping after a short while.
 */
object CaptchaAlert {
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var active = false
    private val handler = Handler(Looper.getMainLooper())
    private val stopper = Runnable { stop() }

    fun start(context: Context) {
        val app = context.applicationContext
        try {
            if (active) return
            active = true
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            if (uri != null) {
                val r = RingtoneManager.getRingtone(app, uri)
                if (Build.VERSION.SDK_INT >= 28 && r != null) {
                    r.isLooping = true
                    r.audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                }
                r?.play()
                ringtone = r
            }
            val vib = try {
                if (Build.VERSION.SDK_INT >= 31) {
                    val vm = app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager
                    vm?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
            } catch (_: Throwable) {
                null
            }
            if (vib != null) {
                val pattern = longArrayOf(0, 800, 400, 800, 400, 800, 400)
                try {
                    if (Build.VERSION.SDK_INT >= 26) {
                        vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
                    } else {
                        @Suppress("DEPRECATION")
                        vib.vibrate(pattern, 0)
                    }
                } catch (_: Throwable) {
                }
                vibrator = vib
            }
            handler.removeCallbacks(stopper)
            handler.postDelayed(stopper, 15_000L)
        } catch (_: Throwable) {
        }
    }

    fun stop() {
        if (!active) return
        active = false
        handler.removeCallbacks(stopper)
        try {
            ringtone?.stop()
        } catch (_: Throwable) {
        }
        ringtone = null
        try {
            vibrator?.cancel()
        } catch (_: Throwable) {
        }
        vibrator = null
    }
}
