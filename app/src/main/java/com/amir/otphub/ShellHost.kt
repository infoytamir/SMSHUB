package com.amir.otphub

/**
 * Bridge between the native shell ([MainActivity]) and the individual screens.
 *
 * The shell owns all networking and cached state; screens only render from and
 * send actions through this interface. This keeps `MainActivity` free of widget
 * code and each screen free of transport concerns.
 */
interface ShellHost {

    // ---- Cached data ----------------------------------------------------
    fun user(): User
    fun config(): AppConfig
    fun active(): List<ActiveNumber>
    fun events(): List<OtpEvent>
    fun services(): List<Service>
    fun board(): LeaderBoard

    /** Currency symbol, e.g. "$". */
    fun symbol(): String

    /** Host context used to inflate views and resolve resources. */
    fun context(): android.content.Context

    // ---- Get Number selection ------------------------------------------
    fun selectedService(): Service?
    fun selectedCountry(): Country?
    fun setSelectedService(service: Service)
    fun setSelectedCountry(country: Country)
    fun pickService()
    fun pickCountry()
    fun pickPrefix(current: String, onSet: (String) -> Unit)

    // ---- Actions --------------------------------------------------------
    /** Allocates [qty] numbers for [country]; [cb] receives (ok, error). */
    fun assign(country: Country, prefix: String, qty: Int, cb: (Boolean, String) -> Unit)

    /** Swaps the user's active number(s) for fresh ones. */
    fun changePortfolio(prefix: String, cb: (Boolean, String) -> Unit)

    /** Returns one active number (blank = all) to stock. */
    fun releaseNumber(number: String, cb: () -> Unit)

    fun loadWithdrawals(cb: (List<Withdrawal>) -> Unit)
    fun loadLeaderboard(mode: String, cb: (LeaderBoard?) -> Unit)

    fun refreshAll()
    fun openBot()
    fun enableKeepAlive()
    fun exportHistoryCsv()
    fun signOut()
    fun setTheme(theme: String)
    fun onChangeTheme()
    fun toast(message: String)
}
