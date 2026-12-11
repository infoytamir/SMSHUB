package com.amir.otphub.screens

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.amir.otphub.LeaderBoard
import com.amir.otphub.LeaderRow
import com.amir.otphub.Images
import com.amir.otphub.Pulse
import com.amir.otphub.R
import com.amir.otphub.RewardPlan
import com.amir.otphub.ShellHost
import com.amir.otphub.Ui
import java.util.Locale

/**
 * "Leaderboard" screen: a crown podium, the user's own standing, the real
 * leaderboard reward tiers and the full ranked list for the selected window
 * (today / weekly / all-time).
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

    private val rewardsCard: View = view.findViewById(R.id.lb_rewards_card)
    private val rewardsNote: TextView = view.findViewById(R.id.lb_rewards_note)
    private val rewardsSub: TextView = view.findViewById(R.id.lb_rewards_sub)
    private val rewardsList: LinearLayout = view.findViewById(R.id.lb_rewards_list)
    private val rewardsBar: ProgressBar = view.findViewById(R.id.lb_rewards_bar)
    private val rewardsHint: TextView = view.findViewById(R.id.lb_rewards_hint)

    private val tabToday: TextView = view.findViewById(R.id.lb_tab_today)
    private val tabWeekly: TextView = view.findViewById(R.id.lb_tab_weekly)
    private val tabAllTime: TextView = view.findViewById(R.id.lb_tab_alltime)

    private var mode = "today"
    /** Last board seen per window, so tab switches paint instantly. */
    private val cache = HashMap<String, LeaderBoard>()
    private var loadAtMs = 0L
    private var closesInSec = -1L
    private var loadedMode = ""
    private var lastSig = ""
    private var renderedMode = ""
    private var podiumAnimated = false
    private var rewardsWasVisible = false

    private val gold = Color.parseColor("#FFCD5F")
    private val onGold = Color.parseColor("#2A1A05")
    private val muted = Ui.color("#A6988D", Color.GRAY)

    init {
        tabToday.setOnClickListener { setMode("today") }
        tabWeekly.setOnClickListener { setMode("weekly") }
        tabAllTime.setOnClickListener { setMode("alltime") }
        val liveChip = view.findViewById<View>(R.id.lb_live)
        Pulse.breathe(liveChip, minAlpha = 0.6f, period = 1500L)
        liveChip.setOnClickListener {
            liveChip.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90L)
                .withEndAction {
                    liveChip.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                }.start()
            load(mode, force = true)
        }
    }

    fun refresh() {
        // `state` ships today's board in the same response, so opening the app
        // never waits for a second call. Keep every window we have seen and
        // only repaint the one currently selected.
        val board = shell.board()
        if (board.mode.isNotBlank()) cache[board.mode] = board
        cache[mode]?.let { render(it) }
    }

    /** Called by the shell when a background leaderboard fetch completes. */
    fun onBoard(board: LeaderBoard) {
        if (board.mode.isNotBlank()) cache[board.mode] = board
        if (board.mode == mode) render(board)
    }

    private fun setMode(m: String) {
        if (mode == m) return
        mode = m
        podiumAnimated = false
        lastSig = ""
        paintTabs()
        // Show the last known rows for this window immediately; the refresh
        // below only updates them when it arrives.
        val cached = cache[m]
        if (cached != null) render(cached) else showLoading()
        load(m, force = true)
    }

    private fun load(m: String, force: Boolean) {
        if (!force && cache[m]?.rows?.isNotEmpty() == true) return
        loadedMode = m
        if (cache[m] == null) showLoading()
        shell.loadLeaderboard(m) { board ->
            if (board != null) {
                cache[board.mode] = board
                loadAtMs = System.currentTimeMillis()
                closesInSec = board.closesIn
                if (board.mode == mode) render(board)
            } else if (m == mode && cache[m] == null) {
                // Nothing cached and the slow request failed: say so and let
                // the user retry instead of leaving the tab blank forever.
                empty.text = "Couldn't load ${modeLabel(m)}. Tap to retry."
                empty.visibility = View.VISIBLE
                empty.setOnClickListener { load(m, force = true) }
            }
        }
    }

    private fun showLoading() {
        list.removeAllViews()
        podium.removeAllViews()
        empty.text = "Loading ${modeLabel(mode)}\u2026"
        empty.setOnClickListener(null)
        empty.visibility = View.VISIBLE
    }

    private fun modeLabel(m: String): String = when (m) {
        "weekly" -> "the weekly leaderboard"
        "alltime" -> "the all-time leaderboard"
        else -> "today's leaderboard"
    }

    private fun paintTabs() {
        val onFg = Color.WHITE
        val offFg = muted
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
        // The shell re-pushes the same board every 30s. Repainting identical
        // data would restart the podium animations and make the tab flicker,
        // so only a real change (new OTP, rank, mode or reward config) redraws.
        val sig = signature(board)
        if (sig == lastSig && mode == renderedMode) return
        lastSig = sig
        renderedMode = mode

        paintTabs()
        title.text = when (mode) {
            "weekly" -> "Weekly Leaderboard"
            "alltime" -> "All-Time Leaderboard"
            else -> "Today Leaderboard"
        }
        sub.text = buildSub(board)
        renderPodium(board)
        renderRewards(board)
        renderList(board)
        renderStanding(board)
        empty.setOnClickListener(null)
        empty.setText(R.string.lb_empty)
        empty.visibility = if (board.rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun signature(board: LeaderBoard): String {
        val sb = StringBuilder(mode)
        sb.append('|').append(board.myCount).append('/').append(board.myRank)
        sb.append('/').append(board.closesIn)
        for (row in board.rows) {
            sb.append(';').append(row.uid).append(':').append(row.count).append(':').append(row.rank)
        }
        val rw = board.rewards
        sb.append("|r:").append(rw.symbol).append(rw.daily.on).append(rw.daily.totalRanks)
        for (t in rw.daily.tiers) sb.append(',').append(t.target).append('=').append(t.reward)
        sb.append(";w:").append(rw.weekly.on).append(rw.weekly.totalRanks)
        for (t in rw.weekly.tiers) sb.append(',').append(t.target).append('=').append(t.reward)
        return sb.toString()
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
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    // -----------------------------------------------------------------------
    // Podium
    // -----------------------------------------------------------------------

    private fun renderPodium(board: LeaderBoard) {
        podium.removeAllViews()
        if (board.rows.isEmpty()) return
        val plan = board.rewards.plan(mode)
        val symbol = board.symbol.ifBlank { shell.user().symbol }

        // Podium order: 2nd, 1st, 3rd (1st in the middle, raised).
        val order = listOfNotNull(rowAt(board, 1), rowAt(board, 0), rowAt(board, 2))
        for ((index, row) in order.withIndex()) {
            val item = Ui.inflate(view.context, R.layout.item_leader_podium, podium)
            val frame = item.findViewById<FrameLayout>(R.id.item_pod_frame)
            val photo = item.findViewById<ImageView>(R.id.item_pod_photo)
            val crown = item.findViewById<ImageView>(R.id.item_pod_crown)
            val name = item.findViewById<TextView>(R.id.item_pod_name)
            val count = item.findViewById<TextView>(R.id.item_pod_count)
            val reward = item.findViewById<TextView>(R.id.item_pod_reward)
            val pedestal = item.findViewById<View>(R.id.item_pod_pedestal)
            val rankTv = item.findViewById<TextView>(R.id.item_pod_rank)

            val frameH: Int
            val avatar: Int
            val crownW: Int
            val crownH: Int
            val pedestalH: Int
            val ring: Int
            val podBg: Int
            val crownSrc: Int
            val rankColor: Int
            when (row.rank) {
                1 -> {
                    frameH = 112; avatar = 78; crownW = 40; crownH = 31; pedestalH = 96
                    ring = R.drawable.bg_ring_gold; podBg = R.drawable.bg_podium_gold
                    crownSrc = R.drawable.ic_crown_gold; rankColor = Color.parseColor("#FFE7B0")
                }
                2 -> {
                    frameH = 100; avatar = 64; crownW = 30; crownH = 23; pedestalH = 76
                    ring = R.drawable.bg_ring_silver; podBg = R.drawable.bg_podium_silver
                    crownSrc = R.drawable.ic_crown_silver; rankColor = Color.parseColor("#EAF0FA")
                }
                else -> {
                    frameH = 92; avatar = 56; crownW = 26; crownH = 20; pedestalH = 64
                    ring = R.drawable.bg_ring_bronze; podBg = R.drawable.bg_podium_bronze
                    crownSrc = R.drawable.ic_crown_bronze; rankColor = Color.parseColor("#FFD3AE")
                }
            }

            (frame.layoutParams as? LinearLayout.LayoutParams)?.height = Ui.dp(view.context, frameH)
            (photo.layoutParams as? FrameLayout.LayoutParams)?.let {
                it.width = Ui.dp(view.context, avatar)
                it.height = Ui.dp(view.context, avatar)
                photo.layoutParams = it
            }
            photo.setBackgroundResource(ring)
            (crown.layoutParams as? FrameLayout.LayoutParams)?.let {
                it.width = Ui.dp(view.context, crownW)
                it.height = Ui.dp(view.context, crownH)
                crown.layoutParams = it
            }
            crown.setImageResource(crownSrc)
            (pedestal.layoutParams as? LinearLayout.LayoutParams)?.height = Ui.dp(view.context, pedestalH)
            pedestal.setBackgroundResource(podBg)

            name.text = row.name
            count.text = "${row.count} OTP"
            rankTv.text = "#${row.rank}"
            rankTv.setTextColor(rankColor)

            // Reward this user has already unlocked by completing tiers.
            val unlocked = plan?.unlocked(row.count) ?: 0.0
            if (plan != null && unlocked > 0.0) {
                reward.visibility = View.VISIBLE
                reward.text = money(symbol, unlocked)
            } else {
                reward.visibility = View.GONE
            }

            // Real photo via the server proxy (uid known), public t.me userpic as
            // the fallback, and a coloured letter avatar when there is no photo.
            val primary = Ui.avatarProxy(row.uid)
            val src = primary.ifBlank { row.photoUrl }
            val second = row.photoUrl.takeIf { primary.isNotBlank() && it.isNotBlank() }
            Images.loadCircle(src, photo, R.drawable.ic_avatar, second, row.name)

            // Staggered entrance: a small pop for each place (first paint only).
            if (!podiumAnimated) {
                item.alpha = 0f
                item.translationY = Ui.dp(view.context, 14).toFloat()
                item.scaleX = 0.94f
                item.scaleY = 0.94f
                item.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(60L + index * 70L)
                    .setDuration(240L)
                    .start()
            }

            podium.addView(item)
        }
        podiumAnimated = true
    }

    private fun rowAt(board: LeaderBoard, index: Int): LeaderRow? = board.rows.getOrNull(index)

    // -----------------------------------------------------------------------
    // Reward tiers
    // -----------------------------------------------------------------------

    private fun renderRewards(board: LeaderBoard) {
        val plan = board.rewards.plan(mode)
        if (plan == null || plan.tiers.isEmpty()) {
            rewardsCard.visibility = View.GONE
            rewardsWasVisible = false
            return
        }
        val symbol = board.symbol.ifBlank { shell.user().symbol }
        val myCount = currentCount(board)

        rewardsNote.text = if (plan.totalRanks > 0) "TOP ${plan.totalRanks} PAID" else "ALL RANKS PAID"
        rewardsSub.text = when (mode) {
            "weekly" -> "Weekly tier rewards — complete a target to get paid."
            else -> "Complete today's OTP targets to earn cash rewards."
        }

        rewardsList.removeAllViews()
        for (tier in plan.tiers) {
            val item = Ui.inflate(view.context, R.layout.item_lb_tier, rewardsList)
            val target = item.findViewById<TextView>(R.id.item_tier_target)
            val value = item.findViewById<TextView>(R.id.item_tier_reward)
            val done = myCount >= tier.target
            target.text = "${tier.target} OTP"
            target.setTextColor(if (done) onGold else Ui.color("#F7F1EA", Color.WHITE))
            value.text = money(symbol, tier.reward)
            value.setTextColor(if (done) Color.parseColor("#6A4308") else gold)
            item.setBackgroundResource(if (done) R.drawable.bg_tier_done else R.drawable.bg_tier_todo)
            rewardsList.addView(item)
        }

        val next = plan.next(myCount)
        if (next != null) {
            rewardsBar.progress = (myCount * 100 / next.target).coerceIn(0, 100)
            rewardsHint.text =
                "${next.target - myCount} more OTP to unlock ${money(symbol, next.reward)}" +
                    rankNote(plan, board)
        } else {
            rewardsBar.progress = 100
            rewardsHint.text =
                "All tiers unlocked — ${money(symbol, plan.unlocked(myCount))} earned" +
                    rankNote(plan, board)
        }
        rewardsBar.progressTintList = ColorStateList.valueOf(gold)

        rewardsCard.visibility = View.VISIBLE
        if (!rewardsWasVisible) {
            // Fade the card in the first time instead of snapping it into place.
            rewardsCard.alpha = 0f
            rewardsCard.animate().alpha(1f).setDuration(220L).start()
            rewardsWasVisible = true
        }
    }

    private fun rankNote(plan: RewardPlan, board: LeaderBoard): String {
        if (plan.totalRanks <= 0) return ""
        val rank = board.myRank
        return if (rank > plan.totalRanks) " · reach top ${plan.totalRanks} to get paid" else ""
    }

    private fun currentCount(board: LeaderBoard): Int = board.myCount

    // -----------------------------------------------------------------------
    // Ranked list
    // -----------------------------------------------------------------------

    private fun renderList(board: LeaderBoard) {
        list.removeAllViews()
        val plan = board.rewards.plan(mode)
        val symbol = board.symbol.ifBlank { shell.user().symbol }
        for (row in board.rows) {
            val item = Ui.inflate(view.context, R.layout.item_leader_rank, list)
            val photo = item.findViewById<ImageView>(R.id.item_lb_photo)
            item.findViewById<TextView>(R.id.item_lb_rank).text = "#${row.rank}"
            item.findViewById<TextView>(R.id.item_lb_name).text = row.name
            item.findViewById<TextView>(R.id.item_lb_sub).text =
                if (row.sub.isNotBlank()) "ID ${row.sub}" else ""
            item.findViewById<TextView>(R.id.item_lb_count).text = "${row.count} OTP"
            val rewardTv = item.findViewById<TextView>(R.id.item_lb_reward)
            val unlocked = plan?.unlocked(row.count) ?: 0.0
            if (plan != null && unlocked > 0.0) {
                rewardTv.visibility = View.VISIBLE
                rewardTv.text = money(symbol, unlocked)
            } else {
                rewardTv.visibility = View.GONE
            }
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
        val mine = board.rows.firstOrNull { it.me }
        val myRank = board.myRank
        if (mine == null && myRank > 0) {
            val item = Ui.inflate(view.context, R.layout.item_leader_rank, list)
            val photo = item.findViewById<ImageView>(R.id.item_lb_photo)
            item.findViewById<TextView>(R.id.item_lb_rank).text = "#$myRank"
            item.findViewById<TextView>(R.id.item_lb_name).text = shell.user().displayName
            item.findViewById<TextView>(R.id.item_lb_sub).text = "ID ${maskId(shell.user().id)}"
            val myCount = currentCount(board)
            item.findViewById<TextView>(R.id.item_lb_count).text = "$myCount OTP"
            val rewardTv = item.findViewById<TextView>(R.id.item_lb_reward)
            val unlocked = plan?.unlocked(myCount) ?: 0.0
            if (plan != null && unlocked > 0.0) {
                rewardTv.visibility = View.VISIBLE
                rewardTv.text = money(symbol, unlocked)
            } else {
                rewardTv.visibility = View.GONE
            }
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
        val rank = board.myRank
        val count = currentCount(board)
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

    private fun money(symbol: String, value: Double): String {
        val sym = symbol.ifBlank { "$" }
        return sym + String.format(Locale.US, "%.2f", value)
    }

    private fun maskId(id: Long): String {
        val s = id.toString()
        return if (s.length <= 6) s else s.take(3) + "***" + s.takeLast(3)
    }
}
