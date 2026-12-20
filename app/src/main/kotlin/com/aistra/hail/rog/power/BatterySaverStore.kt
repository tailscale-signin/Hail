package com.aistra.hail.rog.power

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class ManagedApp(val pkg: String, val uid: Int, val installed: Long, val owned: Boolean,
    val enabled: Boolean = true, val exemptUntil: Long = 0)

internal class BatterySaverStore(context: Context) {
    private val prefs = context.getSharedPreferences("hail_battery_saver", Context.MODE_PRIVATE)
    fun apps(): List<ManagedApp> {
        val array = JSONArray(prefs.getString("apps", "[]"))
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            ManagedApp(o.getString("pkg"), o.getInt("uid"), o.getLong("installed"), o.getBoolean("owned"),
                o.getBoolean("enabled"), o.optLong("until", 0))
        }
    }
    fun save(apps: List<ManagedApp>) {
        val a = JSONArray()
        apps.forEach { a.put(JSONObject().put("pkg", it.pkg).put("uid", it.uid).put("installed", it.installed)
            .put("owned", it.owned).put("enabled", it.enabled).put("until", it.exemptUntil)) }
        check(prefs.edit().putString("apps", a.toString()).commit()) { "Could not save battery policy" }
    }
    var followAndroid: Boolean
        get() = prefs.getBoolean("follow_android", true)
        set(value) { check(prefs.edit().putBoolean("follow_android", value).commit()) }
    var global: Boolean
        get() = prefs.getBoolean("global", false)
        set(value) { check(prefs.edit().putBoolean("global", value).commit()) }
    var display: DisplaySaving
        get() = DisplaySaving.entries.firstOrNull { it.name == prefs.getString("display", null) } ?: DisplaySaving.EXTREME
        set(value) { check(prefs.edit().putString("display", value.name).commit()) }
}

internal object BatteryExemptionPolicy {
    const val DURATION = 30 * 60 * 1000L
    fun deadline(now: Long) = now + DURATION
    fun active(until: Long, now: Long, foreground: Boolean) =
        until > 0 && (foreground || until > now)
    /** The pause lasts through the current visit, then 30 minutes after departure. */
    fun onFocusChange(until: Long, now: Long, leaving: Boolean, entering: Boolean): Long = when {
        until <= 0 -> 0L
        leaving -> deadline(now)
        entering && until <= now -> 0L
        else -> until
    }

    /** Reject implausible persisted deadlines after a clock change. */
    fun bounded(until: Long, now: Long) = if (until <= 0) 0L else minOf(until, deadline(now))
}

/** Home indicates the user's Hail policy, independently of Android app-op restrictions. */
internal object BatteryBadgePolicy {
    fun visible(managed: Boolean, paused: Boolean, unavailable: Boolean): Boolean =
        managed && !paused && !unavailable
}
