package com.amir.otphub

import org.json.JSONArray
import org.json.JSONObject

/**
 * Parsed view-models for the native SMS HUB screens.
 *
 * Every shape here mirrors the JSON returned by the bot's mini-app bridge
 * (`otp_miniapp.py` behind `api.php`). Parsing is defensive: missing keys fall
 * back to sane defaults so a partial response never crashes the UI.
 */

data class User(
    val id: Long = 0,
    val firstName: String = "",
    val username: String = "",
    val photoUrl: String = "",
    val balance: Double = 0.0,
    val totalOtps: Int = 0,
    val totalRefers: Int = 0,
    val earned: Double = 0.0,
    val withdrawn: Double = 0.0,
    val banned: Boolean = false,
    val currency: String = "USDT",
    val symbol: String = "$",
    val wallet: String = "",
    val refLevel: String = "",
    val refRate: Double = 0.0,
    val refIncome: Double = 0.0,
    val refMin: Int = 0,
    val refNextAt: Int = 0,
) {
    val displayName: String
        get() = when {
            username.isNotBlank() -> "@$username"
            firstName.isNotBlank() -> firstName
            id > 0 -> "User $id"
            else -> "—"
        }

    companion object {
        fun parse(o: JSONObject?): User {
            if (o == null) return User()
            val ref = o.optJSONObject("ref") ?: JSONObject()
            return User(
                id = o.optLong("id", 0L),
                firstName = o.optString("first_name", ""),
                username = o.optString("username", ""),
                photoUrl = o.optString("photo_url", o.optString("photo", "")),
                balance = o.optDouble("balance", 0.0),
                totalOtps = o.optInt("total_otps", 0),
                totalRefers = o.optInt("total_refers", 0),
                earned = o.optDouble("earned", o.optDouble("balance", 0.0)),
                withdrawn = o.optDouble("withdrawn", 0.0),
                banned = o.optBoolean("banned", false),
                currency = o.optString("currency", "USDT"),
                symbol = o.optString("symbol", "$"),
                wallet = o.optString("wallet", ""),
                refLevel = ref.optString("level", ""),
                refRate = ref.optDouble("rate", 0.0),
                refIncome = ref.optDouble("income", 0.0),
                refMin = ref.optInt("min", 0),
                refNextAt = ref.optInt("next_at", 0),
            )
        }
    }
}

data class AppConfig(
    val minWithdraw: Double = 0.0,
    val currency: String = "USDT",
    val symbol: String = "$",
    val methods: List<String> = emptyList(),
    val withdrawOn: Boolean = true,
    val polygonMin: Double = 0.0,
    val numReq: Int = 1,
    val supportUrl: String = "",
    val otpGroupUrl: String = "",
    val botUsername: String = "",
    val botName: String = "",
    val botPhoto: String = "",
) {
    companion object {
        fun parse(o: JSONObject?): AppConfig {
            if (o == null) return AppConfig()
            val methods = mutableListOf<String>()
            val arr = o.optJSONArray("methods")
            if (arr != null) for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) methods.add(s)
            }
            // Fall back to walletMethods[].name when the plain list is absent.
            if (methods.isEmpty()) {
                val wm = o.optJSONArray("walletMethods")
                if (wm != null) for (i in 0 until wm.length()) {
                    val n = wm.optJSONObject(i)?.optString("name", "").orEmpty()
                    if (n.isNotBlank()) methods.add(n)
                }
            }
            return AppConfig(
                minWithdraw = o.optDouble("minWithdraw", 0.0),
                currency = o.optString("currency", "USDT"),
                symbol = o.optString("symbol", "$"),
                methods = methods,
                withdrawOn = o.optBoolean("withdrawOn", true),
                polygonMin = o.optDouble("polygonMin", 0.0),
                numReq = o.optInt("numReq", 1),
                supportUrl = o.optString("supportUrl", ""),
                otpGroupUrl = o.optString("otpGroupUrl", ""),
                botUsername = o.optString("botUsername", ""),
                botName = o.optString("botName", ""),
                botPhoto = o.optString("botPhoto", ""),
            )
        }
    }
}

data class Country(
    val key: String = "",
    val name: String = "",
    val code: String = "",
    val flag: String = "",
    val count: Int = 0,
    val price: Double = 0.0,
    val live: Boolean = false,
) {
    companion object {
        fun parse(o: JSONObject): Country = Country(
            key = o.optString("key", ""),
            name = o.optString("name", ""),
            code = o.optString("code", ""),
            flag = o.optString("flag", ""),
            count = o.optInt("count", 0),
            price = o.optDouble("price", 0.0),
            live = o.optBoolean("live", false),
        )
    }
}

data class Service(
    val key: String = "",
    val name: String = "",
    val icon: String = "",
    val color: String = "",
    val count: Int = 0,
    val countries: List<Country> = emptyList(),
) {
    companion object {
        fun parse(o: JSONObject): Service {
            val out = mutableListOf<Country>()
            val arr = o.optJSONArray("countries")
            if (arr != null) for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out.add(Country.parse(it)) }
            }
            return Service(
                key = o.optString("key", ""),
                name = o.optString("name", ""),
                icon = o.optString("icon", ""),
                color = o.optString("color", ""),
                count = o.optInt("count", 0),
                countries = out,
            )
        }
    }
}

data class ActiveNumber(
    val number: String = "",
    val service: String = "",
    val serviceKey: String = "",
    val country: String = "",
    val countryKey: String = "",
    val countryCode: String = "",
    val flag: String = "",
    val rate: Double = 0.0,
    val otpCount: Int = 0,
    val assignedAt: Double = 0.0,
    val expiresAt: Double = 0.0,
) {
    companion object {
        fun parse(o: JSONObject): ActiveNumber = ActiveNumber(
            number = o.optString("number", ""),
            service = o.optString("service", ""),
            serviceKey = o.optString("service_key", ""),
            country = o.optString("country", ""),
            countryKey = o.optString("country_key", ""),
            countryCode = o.optString("country_code", ""),
            flag = o.optString("flag", ""),
            rate = o.optDouble("rate", 0.0),
            otpCount = o.optInt("otp_count", 0),
            assignedAt = o.optDouble("assigned_at", 0.0),
            expiresAt = o.optDouble("expires_at", 0.0),
        )
    }
}

data class OtpEvent(
    val id: String = "",
    val number: String = "",
    val otp: String = "",
    val message: String = "",
    val service: String = "",
    val country: String = "",
    val countryCode: String = "",
    val flag: String = "",
    val ts: Double = 0.0,
    val owner: Long = 0L,
) {
    companion object {
        /** Some bridge builds report milliseconds; everything else expects seconds. */
        private fun normalizeTs(value: Double): Double =
            if (value > 100_000_000_000.0) value / 1000.0 else value

        fun parse(o: JSONObject): OtpEvent = OtpEvent(
            id = o.optString("id", ""),
            number = o.optString("number", ""),
            otp = o.optString("otp", ""),
            message = o.optString("message", ""),
            service = o.optString("service", ""),
            country = o.optString("country", ""),
            countryCode = o.optString("country_code", ""),
            flag = o.optString("flag", ""),
            ts = normalizeTs(o.optDouble("ts", 0.0)),
            owner = o.optLong("owner", 0L),
        )
    }
}

data class Withdrawal(
    val id: Long = 0,
    val amount: Double = 0.0,
    val method: String = "",
    val account: String = "",
    val status: String = "pending",
    val ts: Double = 0.0,
    val requestId: String = "",
) {
    companion object {
        fun parse(o: JSONObject): Withdrawal = Withdrawal(
            id = o.optLong("id", 0L),
            amount = o.optDouble("amount", 0.0),
            method = o.optString("method", ""),
            account = o.optString("account", ""),
            status = o.optString("status", "pending").lowercase(),
            ts = o.optDouble("ts", 0.0),
            requestId = o.optString("request_id", ""),
        )
    }
}

data class AppNotification(
    val id: Long = 0,
    val kind: String = "",
    val title: String = "",
    val text: String = "",
    val status: String = "info",
    val ts: Double = 0.0,
) {
    companion object {
        fun parse(o: JSONObject): AppNotification = AppNotification(
            id = o.optLong("id", 0L),
            kind = o.optString("kind", ""),
            title = o.optString("title", ""),
            text = o.optString("text", ""),
            status = o.optString("status", "info").lowercase(),
            ts = o.optDouble("ts", 0.0),
        )
    }
}

data class LeaderRow(
    val rank: Int = 0,
    val name: String = "",
    val sub: String = "",
    val count: Int = 0,
    val me: Boolean = false,
    val photoUrl: String = "",
    val uid: Long = 0,
) {
    companion object {
        fun parse(o: JSONObject): LeaderRow = LeaderRow(
            rank = o.optInt("rank", 0),
            name = o.optString("name", ""),
            sub = o.optString("sub", ""),
            count = o.optInt("count", 0),
            me = o.optBoolean("me", false),
            photoUrl = o.optString("photo_url", o.optString("avatar", "")),
            uid = o.optLong("uid", 0L),
        )
    }
}

/** One "reach [target] OTP → earn [reward]" leaderboard tier. */
data class RewardTier(
    val target: Int = 0,
    val reward: Double = 0.0,
)

/** Reward plan for one window (daily/weekly) as configured in the bot admin. */
data class RewardPlan(
    val on: Boolean = false,
    val tiers: List<RewardTier> = emptyList(),
    val totalRanks: Int = 0,
) {
    /** Sum of every tier [count] has already completed. */
    fun unlocked(count: Int): Double =
        tiers.filter { count >= it.target }.sumOf { it.reward }

    /** First tier still out of reach, if any. */
    fun next(count: Int): RewardTier? = tiers.firstOrNull { count < it.target }
}

data class LeaderRewards(
    val currency: String = "USDT",
    val symbol: String = "$",
    val daily: RewardPlan = RewardPlan(),
    val weekly: RewardPlan = RewardPlan(),
) {
    fun plan(mode: String): RewardPlan? = when (mode) {
        "today" -> daily.takeIf { it.on && it.tiers.isNotEmpty() }
        "weekly" -> weekly.takeIf { it.on && it.tiers.isNotEmpty() }
        else -> null
    }

    companion object {
        fun parse(o: JSONObject?): LeaderRewards {
            if (o == null) return LeaderRewards()
            fun plan(raw: JSONObject?): RewardPlan {
                if (raw == null) return RewardPlan()
                val tiers = mutableListOf<RewardTier>()
                raw.optJSONArray("tiers")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val t = arr.optJSONObject(i) ?: continue
                        val target = t.optInt("target", 0)
                        val reward = t.optDouble("reward", 0.0)
                        if (target > 0 && reward > 0.0) tiers.add(RewardTier(target, reward))
                    }
                }
                return RewardPlan(
                    on = raw.optBoolean("on", false),
                    tiers = tiers.sortedBy { it.target },
                    totalRanks = raw.optInt("total_ranks", 0),
                )
            }
            return LeaderRewards(
                currency = o.optString("currency", "USDT"),
                symbol = o.optString("symbol", "$"),
                daily = plan(o.optJSONObject("daily")),
                weekly = plan(o.optJSONObject("weekly")),
            )
        }
    }
}

data class LeaderBoard(
    val mode: String = "today",
    val label: String = "",
    val closesIn: Long = -1L,
    val rows: List<LeaderRow> = emptyList(),
    val myCount: Int = 0,
    val myRank: Int = 0,
    val myPhotoUrl: String = "",
    val title: String = "",
    val rewards: LeaderRewards = LeaderRewards(),
    val symbol: String = "$",
) {
    companion object {
        fun parse(o: JSONObject?): LeaderBoard {
            if (o == null) return LeaderBoard()
            val rows = mutableListOf<LeaderRow>()
            val arr = o.optJSONArray("items")
            if (arr != null) for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { rows.add(LeaderRow.parse(it)) }
            }
            val me = o.optJSONObject("me") ?: JSONObject()
            val closes = if (o.has("closes_in") && !o.isNull("closes_in")) o.optLong("closes_in", -1L) else -1L
            return LeaderBoard(
                mode = o.optString("mode", "today"),
                label = o.optString("label", ""),
                closesIn = closes,
                rows = rows,
                myCount = me.optInt("count", 0),
                myRank = me.optInt("rank", 0),
                myPhotoUrl = me.optString("photo_url", me.optString("avatar", "")),
                title = o.optString("title", ""),
                rewards = LeaderRewards.parse(o.optJSONObject("rewards")),
                symbol = o.optString("symbol", "$"),
            )
        }
    }
}

/** Small JSON helpers shared by the parsers above. */
internal fun JSONArray.objects(): List<JSONObject> {
    val out = ArrayList<JSONObject>(length())
    for (i in 0 until length()) optJSONObject(i)?.let { out.add(it) }
    return out
}
