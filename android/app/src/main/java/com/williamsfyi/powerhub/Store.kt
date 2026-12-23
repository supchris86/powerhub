package com.williamsfyi.powerhub

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Starter(
    val address: String,
    val name: String,
    val model: String = "",
    val hardware: String = "",
    val firmware: String = "",
)

data class Settings(
    val fahrenheit: Boolean = true,
    val batteryAlerts: Boolean = true,
    val safetyAlerts: Boolean = true,
    val watchLink: Boolean = true,
    val reminderMonths: Int = 3, // 0 = off
)

/** Everything PowerHub keeps: the paired jump starter, the last reading, and settings. */
class Store private constructor(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("powerhub", Context.MODE_PRIVATE)

    private val _starter = MutableStateFlow(loadStarter())
    val starter: StateFlow<Starter?> = _starter
    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<Settings> = _settings
    private val _last = MutableStateFlow(loadLast())
    /** Last reading we got, from a connection or (battery only) an advertisement. */
    val last: StateFlow<Reading?> = _last

    private fun loadStarter(): Starter? {
        val a = p.getString("addr", null) ?: return null
        return Starter(a, p.getString("name", "Jump starter")!!, p.getString("model", "")!!,
            p.getString("hw", "")!!, p.getString("fw", "")!!)
    }

    fun saveStarter(s: Starter?) {
        p.edit().apply {
            if (s == null) {
                listOf("addr", "name", "model", "hw", "fw", "l_at", "alert_band", "full_at").forEach(::remove)
            } else {
                putString("addr", s.address); putString("name", s.name); putString("model", s.model)
                putString("hw", s.hardware); putString("fw", s.firmware)
            }
        }.apply()
        _starter.value = s
        if (s == null) _last.value = null
    }

    private fun loadSettings() = Settings(
        fahrenheit = p.getBoolean("f", true),
        batteryAlerts = p.getBoolean("batt", true),
        safetyAlerts = p.getBoolean("safety", true),
        watchLink = p.getBoolean("watch", true),
        reminderMonths = p.getInt("remind", 3),
    )

    fun update(f: (Settings) -> Settings) {
        val s = f(_settings.value)
        p.edit().putBoolean("f", s.fahrenheit).putBoolean("batt", s.batteryAlerts)
            .putBoolean("safety", s.safetyAlerts).putBoolean("watch", s.watchLink)
            .putInt("remind", s.reminderMonths).apply()
        _settings.value = s
    }

    private fun loadLast(): Reading? {
        if (!p.contains("l_at")) return null
        return Reading(p.getBoolean("l_plug", false), Clamps.of(p.getInt("l_cl", 0)),
            p.getInt("l_bat", 0), p.getInt("l_t", Int.MIN_VALUE), p.getLong("l_at", 0))
    }

    fun record(r: Reading) {
        _last.value = r
        p.edit().putBoolean("l_plug", r.plugged).putInt("l_cl", r.clamps.code).putInt("l_bat", r.battery)
            .putInt("l_t", r.tempC).putLong("l_at", r.at).apply()
        if (r.battery >= 100) markFull()
    }

    /** From a scan: only the battery is known, so keep the rest from the last connection. */
    fun recordBattery(battery: Int) {
        val old = _last.value
        record((old ?: Reading(false, Clamps.NOT_CONNECTED, battery, Int.MIN_VALUE, 0))
            .copy(battery = battery, at = System.currentTimeMillis()))
    }

    /** Which alert band we last told the user about: 100 (full), 60, 30. */
    var alertBand: Int
        get() = p.getInt("alert_band", 100)
        set(v) { p.edit().putInt("alert_band", v).apply() }

    /** When the jump starter was last seen full, for the "recharge every few months" reminder. */
    val fullAt: Long get() = p.getLong("full_at", 0)
    fun markFull() { p.edit().putLong("full_at", System.currentTimeMillis()).apply() }
    var remindedAt: Long
        get() = p.getLong("reminded_at", 0)
        set(v) { p.edit().putLong("reminded_at", v).apply() }

    companion object {
        @Volatile private var instance: Store? = null
        fun get(ctx: Context): Store =
            instance ?: synchronized(this) { instance ?: Store(ctx.applicationContext).also { instance = it } }
    }
}
