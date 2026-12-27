package com.aistra.hail.rog.power

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Values are strings, including a sentinel for an absent Android setting. */
internal data class PowerLease(val key: String, val original: String, val requested: String,
    val fingerprint: String, val uid: Int, val generation: Long)

internal enum class ReleaseDecision { RESTORE, ALREADY_RESTORED, EXTERNAL_CHANGE, UNKNOWN, WRONG_DEVICE }

internal object PowerOwnership {
    fun release(lease: PowerLease, observed: String?, fingerprint: String, uid: Int): ReleaseDecision = when {
        lease.fingerprint != fingerprint || lease.uid != uid -> ReleaseDecision.WRONG_DEVICE
        observed == null -> ReleaseDecision.UNKNOWN
        observed == lease.original -> ReleaseDecision.ALREADY_RESTORED
        observed == lease.requested -> ReleaseDecision.RESTORE
        else -> ReleaseDecision.EXTERNAL_CHANGE
    }
    /** During a display retarget, even a return to the original value can be a manual override. */
    fun preserveOnRetarget(decision: ReleaseDecision): Boolean =
        decision == ReleaseDecision.EXTERNAL_CHANGE || decision == ReleaseDecision.ALREADY_RESTORED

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
