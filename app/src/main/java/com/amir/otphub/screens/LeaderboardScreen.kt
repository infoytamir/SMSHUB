package com.amir.otphub.screens

import android.graphics.Color
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.amir.otphub.LeaderBoard
import com.amir.otphub.LeaderRow
import com.amir.otphub.Images
import com.amir.otphub.R
import com.amir.otphub.ShellHost
import com.amir.otphub.Ui

/**
 * "Leaderboard" screen: a 3-place podium, the user's own standing card and the
 * full ranked list for the selected window (today / weekly / all-time).
 * Profile pictures are shown next to each user.
 */
class LeaderboardScreen(private val shell: ShellHost) {

    val view: View = Ui.inflate(shell.context(), R.layout.fragment_leaderboard, null)

    private val title: TextView = view.findViewById(R.id.lb_title)
    private val sub: TextView = view.findViewById(R.id.lb_sub)
    private val podium: LinearLayout = view.findViewById(R.id.lb_podium)
    private val list: LinearLayout = view.findViewById(R.id.lb_list)
    private val empty: TextView = view.findViewById(R.id.lb_empty)

    private val meName: TextView = view.findViewById(R.id.lb_me_name)
    private val meRank: TextView = view.findViewById(R.id.lb_me_rank)
    private val mePhoto: ImageView = view.findViewById(R.id.lb_me_photo)
    private val meBar: ProgressBar = view.findViewById(R.id.lb_me_bar)
    private val meHint: TextView = view.findViewById(R.id.lb_me_hint)

    private val tabToday: TextView = view.findViewById(R.id.lb_tab_today)
    private val tabWeekly: TextView = view.findViewById(R.id.lb_tab_weekly)
    private val tabAllTime: TextView = view.findViewById(R.id.lb_tab_alltime)

    private var mode = "today"
    private var loadAtMs = 0L
    private var closesInSec = -1L
    private var loadedMode = ""

    init {
        tabToday.setOnClickListener { setMode("today") }
        tabWeekly.setOnClickListener { setMode("weekly") }
        tabAllTime.setOnClickListener { setMode("alltime") }
        view.findViewById<View>(R.id.lb_live).setOnClickListener {
            load(mode, force = true)
        }
    }

    fun refresh() {
        // Render the shell's cached board. The shell performs exactly one
        // leaderboard fetch per refresh cycle (see MainActivity.loadBoard) and
        // pushes it through onBoard(); fetching here too would double every
        // request. Mode switches and the LIVE chip fetch explicitly.
        val board = shell.board()
        // Don't paint another window's rows under this window's tab.
        if (board.rows.isNotEmpty() && board.mode.isNotBlank() && board.mode != mode) return
        render(board)
    }

    /** Called by the shell when a background leaderboard fetch completes. */
    fun onBoard(board: LeaderBoard) {
        if (board.mode == mode) render(board)
    }

    private fun setMode(m: String) {
        mode = m
        paintTabs()
        load(m, force = true)
    }

    private fun load(m: String, force: Boolean) {
        if (!force && loadedMode == m && shell.board().rows.isNotEmpty()) return
        loadedMode = m
        shell.loadLeaderboard(m) { board ->
            if (board != null) {
                loadAtMs = System.currentTimeMillis()
                closesInSec = board.closesIn
                render(board)
            }
        }
    }

    private fun paintTabs() {
        val onFg = Color.WHITE
        val offFg = Ui.color("#A6988D", Color.GRAY)
        fun paint(tv: TextView, on: Boolean) {
            tv.background = view.context.getDrawable(
                if (on) R.drawable.bg_btn_orange else R.drawable.bg_pill
            )
            tv.setTextColor(if (on) onFg else offFg)
        }
        paint(tabToday, mode == "today")
        paint(tabWeekly, mode == "weekly")
        paint(tabAllTime, mode == "alltime")
    }

    private fun render(board: LeaderBoard) {
        paintTabs()
        title.text = when (mode) {
            "weekly" -> "Weekly Leaderboard"
            "alltime" -> "All-Time Leaderboard"
            else -> "Today Leaderboard"
        }
        sub.text = buildSub(board)
        renderPodium(board.rows)
        renderList(board.rows)
        renderStanding(board)
        empty.visibility = if (board.rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun buildSub(board: LeaderBoard): String {
        val parts = mutableListOf<String>()
        if (board.label.isNotBlank()) parts.add(board.label)
        if (closesInSec >= 0 && loadAtMs > 0) {
            val elapsed = (System.currentTimeMillis() - loadAtMs) / 1000
            val remain = (closesInSec - elapsed).coerceAtLeast(0)
            parts.add("Resets in " + hms(remain))
        }
        return parts.joinToString("  ·  ").ifBlank { "—" }
    }

    private fun hms(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return String.format("%02d:%02d:%02d", h, m, s)
    }

    private fun renderPodium(rows: List<LeaderRow>) {
        podium.removeAllViews()
        if (rows.size < 1) return
        // Podium order: 2nd, 1st, 3rd (1st in the middle, raised).
        val order = listOfNotNull(
            rows.getOrNull(1),
            rows.getOrNull(0),
            rows.getOrNull(2)
        )
        for (row in order) {
            val item = Ui.inflate(view.context, R.layout.item_leader_podium, podium)
            val photo = item.findViewById<ImageView>(R.id.item_pod_photo)
            item.findViewById<TextView>(R.id.item_pod_name).text = row.name
            item.findViewById<TextView>(R.id.item_pod_count).text = "${row.count} OTP"
            val rankTv = item.findViewById<TextView>(R.id.item_pod_rank)
            rankTv.text = "#${row.rank}"
            val pedestal = item.findViewById<View>(R.id.item_pod_pedestal)
            val height = when (row.rank) {
                1 -> 92
                2 -> 70
                else -> 56
            }
            (pedestal.layoutParams as? LinearLayout.LayoutParams)
                ?.let { it.height = Ui.dp(view.context, height) }
            when (row.rank) {
                1 -> rankTv.setTextColor(Color.parseColor("#E8794A"))
                2 -> rankTv.setTextColor(Color.parseColor("#C9C4CF"))
                else -> rankTv.setTextColor(Color.parseColor("#C79A6B"))
            }
            // Real photo via the server proxy (uid known), public t.me userpic as
            // the fallback, and a coloured letter avatar when there is no photo.
            val primary = Ui.avatarProxy(row.uid)
            val src = primary.ifBlank { row.photoUrl }
            val second = row.photoUrl.takeIf { primary.isNotBlank() && it.isNotBlank() }
            Images.loadCircle(src, photo, R.drawable.ic_avatar, second, row.name)
            podium.addView(item)
        }
    }

    private fun renderList(rows: List<LeaderRow>) {
        list.removeAllViews()
        for (row in rows) {
            val item = Ui.inflate(view.context, R.layout.item_leader_rank, list)
            val photo = item.findViewById<ImageView>(R.id.item_lb_photo)
            item.findViewById<TextView>(R.id.item_lb_rank).text = "#${row.rank}"
            item.findViewById<TextView>(R.id.item_lb_name).text = row.name
            item.findViewById<TextView>(R.id.item_lb_sub).text =
                if (row.sub.isNotBlank()) "ID ${row.sub}" else ""
            item.findViewById<TextView>(R.id.item_lb_count).text = "${row.count} OTP"
            // Real photo via the server proxy (uid known), public t.me userpic as
            // the fallback, and a coloured letter avatar when there is no photo.
            val primary = Ui.avatarProxy(row.uid)
            val src = primary.ifBlank { row.photoUrl }
            val second = row.photoUrl.takeIf { primary.isNotBlank() && it.isNotBlank() }
            Images.loadCircle(src, photo, R.drawable.ic_avatar, second, row.name)
            if (row.me) {
                item.setBackgroundColor(Color.parseColor("#33241C"))
            }
            list.addView(item)
        }

        // Append the user's own row when they are outside the fetched page.
        val mine = rows.firstOrNull { it.me }
        val myRank = shell.board().myRank
        if (mine == null && myRank > 0) {
            val item = Ui.inflate(view.context, R.layout.item_leader_rank, list)
            val photo = item.findViewById<ImageView>(R.id.item_lb_photo)
            item.findViewById<TextView>(R.id.item_lb_rank).text = "#$myRank"
            item.findViewById<TextView>(R.id.item_lb_name).text = shell.user().displayName
            item.findViewById<TextView>(R.id.item_lb_sub).text = "ID ${maskId(shell.user().id)}"
            item.findViewById<TextView>(R.id.item_lb_count).text = "${shell.board().myCount} OTP"
            val u = shell.user()
            val proxy = Ui.avatarProxy(u.id, u.username)
            val primary = proxy.ifBlank { shell.board().myPhotoUrl.ifBlank { u.photoUrl } }
            Images.loadCircle(primary, photo, R.drawable.ic_avatar,
                u.photoUrl.takeIf { proxy.isNotBlank() }, u.displayName)
            item.setBackgroundColor(Color.parseColor("#33241C"))
            list.addView(item)
        }
    }

    private fun renderStanding(board: LeaderBoard) {
        val user = shell.user()
        meName.text = user.displayName
        val rank = if (board.myRank > 0) board.myRank else shell.board().myRank
        val count = if (board.myCount > 0) board.myCount else shell.board().myCount
        meRank.text = if (rank > 0) "Rank #$rank" else "Unranked"

        // Use the server avatar proxy for the current user (their uid is known).
        val proxy = Ui.avatarProxy(user.id, user.username)
        val myPhoto = proxy.ifBlank { board.myPhotoUrl.ifBlank { user.photoUrl } }
        Images.loadCircle(myPhoto, mePhoto, R.drawable.ic_avatar,
            user.photoUrl.takeIf { proxy.isNotBlank() }, user.displayName)

        val top = board.rows.firstOrNull()?.count ?: 0
        val progress = if (top > 0) (count * 100 / top).coerceIn(0, 100) else 0
        meBar.progress = progress

        meHint.text = if (rank > 1) {
            val target = board.rows.getOrNull(rank - 2)?.count
            if (target != null && target > count) {
                "${target - count + 1} more OTP to reach #${rank - 1}"
            } else {
                "$count OTP"
            }
        } else if (rank == 1) {
            "You are #1 — keep it up!"
        } else {
            "Not ranked yet"
        }
    }

    private fun maskId(id: Long): String {
        val s = id.toString()
        return if (s.length <= 6) s else s.take(3) + "***" + s.takeLast(3)
    }
}
