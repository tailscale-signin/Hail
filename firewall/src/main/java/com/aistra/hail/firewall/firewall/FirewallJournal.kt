package com.aistra.hail.firewall.firewall

import android.content.Context
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/** Written synchronously before kernel mutations, including an in-flight target. */
internal class FirewallJournal(context: Context) {
    private val prefs = context.getSharedPreferences("hail_firewall_ownership", Context.MODE_PRIVATE)
    private val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    var chainOwned: Boolean = false
    val records = linkedMapOf<Pair<Int, Int>, FirewallOwnership.Record>() // UID, chain

    init {
        check(boot >= 0) { "Cannot identify this boot; firewall ownership is unavailable" }
        val raw = prefs.getString("journal", null)
        if (raw != null) {
            val json = JSONObject(raw) // Corruption must fail closed, never imply an empty journal.
            if (json.getInt("boot") == boot) {
                chainOwned = json.getBoolean("chainOwned")
                val entries = json.getJSONArray("rules")
                for (index in 0 until entries.length()) {
                    val item = entries.getJSONObject(index)
                    val keys = item.getJSONArray("keys")
                    records[item.getInt("uid") to item.getInt("chain")] = FirewallOwnership.Record(
                        item.getInt("baseline"), item.getInt("last"),
                        if (item.isNull("pending")) null else item.getInt("pending"),
                        item.getBoolean("leased"),
                        (0 until keys.length()).map { keys.getString(it) }.toSet()
                    )
                }
            }
        }
    }

    fun save() {
        val entries = JSONArray()
        records.forEach { (target, record) ->
            entries.put(JSONObject().put("uid", target.first).put("chain", target.second)
                .put("baseline", record.baseline).put("last", record.last)
                .put("pending", record.pending ?: JSONObject.NULL).put("leased", record.leased)
                .put("keys", JSONArray(record.keys.toList())))
        }
        val value = JSONObject().put("boot", boot).put("chainOwned", chainOwned).put("rules", entries).toString()
        check(prefs.edit().putString("journal", value).commit()) { "Could not save firewall restoration journal" }
    }
}
