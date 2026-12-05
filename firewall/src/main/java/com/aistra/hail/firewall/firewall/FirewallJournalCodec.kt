package com.aistra.hail.firewall.firewall

import org.json.JSONArray
import org.json.JSONObject

internal object FirewallJournalCodec {
    data class Legacy(val chainOwned: Boolean, val records: Map<Pair<Int, Int>, FirewallOwnership.Record>)
    fun legacy(raw: String?, boot: Int): Legacy {
        if (raw == null) return Legacy(false, emptyMap())
        val json = JSONObject(raw)
        val previousBoot = json.getInt("boot")
        check(previousBoot >= 0) { "Invalid legacy firewall boot" }
        val chainOwned = json.getBoolean("chainOwned")
        val entries = json.getJSONArray("rules")
        val records = linkedMapOf<Pair<Int, Int>, FirewallOwnership.Record>()
        for (index in 0 until entries.length()) {
            val item = entries.getJSONObject(index)
            val target = item.getInt("uid") to item.getInt("chain")
            val record = FirewallOwnership.Record(item.getInt("baseline"), item.getInt("last"),
                if (item.isNull("pending")) null else item.getInt("pending"), item.getBoolean("leased"), keys(item.getJSONArray("keys")))
            validate(target, record)
            check(records.put(target, record) == null) { "Duplicate legacy firewall target" }
        }
        return if (previousBoot == boot) Legacy(chainOwned, records) else Legacy(false, emptyMap())
    }
    fun keys(array: JSONArray): Set<String> = (0 until array.length()).map {
        array.getString(it).also { key -> check(key.isNotBlank() && key.length <= 512) { "Invalid firewall package key" } }
    }.toSet()
    fun validate(target: Pair<Int, Int>, record: FirewallOwnership.Record) {
        check(target.first >= 0 && target.second in setOf(9, 12)) { "Invalid firewall ownership target" }
        check(record.baseline in setOf(0, 2) && record.last in setOf(0, 2) &&
            (record.pending == null || record.pending in setOf(0, 2))) { "Invalid firewall ownership rule" }
        check(record.keys.all { it.isNotBlank() && it.length <= 512 }) { "Invalid firewall ownership package key" }
    }
}
