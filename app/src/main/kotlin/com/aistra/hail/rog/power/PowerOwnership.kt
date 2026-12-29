package com.aistra.hail.rog.power

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Values are strings, including a sentinel for an absent Android setting. */
internal data class PowerLease(val key: String, val original: String, val requested: String,
    val fingerprint: String, val uid: Int, val generation: Long)

internal enum class ReleaseDecision { RESTORE, ALREADY_RESTORED, EXTERNAL_CHANGE, UNKNOWN }

internal enum class SaverStep { REQUEST, HELD, ALREADY_ON, CHARGING, EXTERNAL_OFF }

internal object PowerOwnership {
    /**
     * For Android's own settings only. They keep their meaning across a system update or a switch
     * between ADB and root, so the observed value is the guard. Requiring the old identity here left
     * the display limited, with no way to restore it, after an update.
     */
    fun release(lease: PowerLease, observed: String?): ReleaseDecision = when {
        observed == null -> ReleaseDecision.UNKNOWN
        same(observed, lease.original) -> ReleaseDecision.ALREADY_RESTORED
        same(observed, lease.requested) -> ReleaseDecision.RESTORE
        else -> ReleaseDecision.EXTERNAL_CHANGE
    }

    /** Android or ASUS can store the same refresh rate as 60, 60.0 or 60.000004. */
    fun same(first: String, second: String): Boolean {
        if (first == second) return true
        val a = first.toFloatOrNull()?.takeIf { it.isFinite() } ?: return false
        val b = second.toFloatOrNull()?.takeIf { it.isFinite() } ?: return false
        return kotlin.math.abs(a - b) < 0.01f
    }

    /**
     * Android turns Battery Saver off by itself on a charger and ignores requests until it is
     * unplugged. That is neither a failed request nor a manual change by the user.
     */
    fun saverStep(owned: Boolean, on: Boolean, charging: Boolean, confirmed: Boolean): SaverStep = when {
        on -> if (owned) SaverStep.HELD else SaverStep.ALREADY_ON
        charging -> SaverStep.CHARGING
        owned && confirmed -> SaverStep.EXTERNAL_OFF
        else -> SaverStep.REQUEST
    }
    fun followExternal(enabled: Boolean, observed: Boolean?, owned: Boolean): Boolean =
        enabled && observed == true && !owned
    fun foregroundTarget(global: Boolean, selected: Boolean, exempt: Boolean, observed: Boolean): Boolean =
        (global || observed && selected) && !(observed && selected && exempt)
}

/** Commit before each mutation. An unreadable state remains in the journal for recovery. */
internal class PowerOwnershipJournal(context: Context) {
    private val prefs = context.getSharedPreferences("hail_unified_power_journal", Context.MODE_PRIVATE)
    fun read(): List<PowerLease> {
        val array = JSONArray(prefs.getString("leases", "[]"))
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            PowerLease(o.getString("key"), o.getString("original"), o.getString("requested"),
                o.getString("fingerprint"), o.getInt("uid"), o.getLong("generation"))
        }
    }
    fun save(leases: List<PowerLease>) {
        val array = JSONArray()
        leases.forEach { l -> array.put(JSONObject().put("key", l.key).put("original", l.original)
            .put("requested", l.requested).put("fingerprint", l.fingerprint).put("uid", l.uid)
            .put("generation", l.generation)) }
        check(prefs.edit().putString("leases", array.toString()).commit()) { "Could not save power recovery state" }
    }
}
