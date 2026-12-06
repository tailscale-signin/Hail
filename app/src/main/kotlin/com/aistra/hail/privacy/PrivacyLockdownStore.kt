package com.aistra.hail.privacy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A single synchronous preference commit precedes every owned Android mutation. Never import this journal. */
internal object PrivacyLockdownStore {
    private const val PREFS = "privacy_lockdown_operation"
    private const val RECORD = "journal_v1"
    private val validPackage = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")
    fun hasRecord(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(RECORD)
    @Synchronized fun read(context: Context): LockdownLedger {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RECORD, null) ?: return LockdownLedger()
        require(raw.length <= 2_000_000) { "Privacy lockdown recovery record is too large" }
        val json = JSONObject(raw)
        require(json.getInt("version") == 1) { "Unsupported privacy lockdown recovery record" }
        fun keys(name: String): Set<String> {
            val array = json.getJSONArray(name)
            require(array.length() <= 8192)
            return List(array.length()) { array.getString(it).also { key -> require(validPackage.matches(key)) } }.toSet()
        }
        val ids = json.getJSONObject("identities")
        require(ids.length() <= 8192)
        val identities = ids.keys().asSequence().associateWith { ids.getString(it) }
        return LockdownLedger(json.getBoolean("requested"), json.getString("mode"), keys("targets"),
            keys("owned"), keys("pending"), keys("overrides"), identities)
    }
    @Synchronized fun update(context: Context, change: (LockdownLedger) -> LockdownLedger): LockdownLedger {
        val next = change(read(context))
        if (!next.requested && next.targets.isEmpty() && next.owned.isEmpty() && next.pending.isEmpty()) {
            if (hasRecord(context)) check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(RECORD).commit())
            return next
        }
        val json = JSONObject().put("version", 1).put("requested", next.requested).put("mode", next.mode)
            .put("targets", JSONArray(next.targets.sorted())).put("owned", JSONArray(next.owned.sorted()))
            .put("pending", JSONArray(next.pending.sorted())).put("overrides", JSONArray(next.overrides.sorted()))
            .put("identities", JSONObject(next.identities))
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(RECORD, json.toString()).commit()) {
            "Could not save privacy lockdown recovery state"
        }
        return next
    }
    fun manualChange(context: Context, packages: Set<String>): Boolean {
        if (packages.isEmpty() || !hasRecord(context)) return false
        val record = read(context)
        if ((packages intersect record.targets).isEmpty()) return false
        update(context) { it.relinquish(packages) }
        return true
    }
}
