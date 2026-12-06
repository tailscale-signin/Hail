package com.aistra.hail.firewall.firewall

import com.aistra.hail.firewall.utils.AppKey

/** Pure ownership decisions shared by the persistent journal and its tests. */
internal object FirewallOwnership {
    data class Record(
        val baseline: Int,
        val last: Int,
        val pending: Int? = null,
        val leased: Boolean = false,
        val keys: Set<String> = emptySet()
    ) {
        fun accepts(observed: Int): Boolean = observed == last || observed == pending || (leased && observed == 2)
    }

    fun error(record: Record?, observed: Int, desired: Int): String? = when {
        observed !in setOf(0, 2) || desired !in setOf(0, 2) -> "Unknown firewall rule; no changes made"
        record == null && observed == 2 -> "This UID is already blocked by another firewall; its rule was preserved"
        record != null && !record.accepts(observed) && !(desired == record.baseline && observed == record.baseline) ->
            "The firewall rule changed outside Hail; its current value was preserved"
        else -> null
    }

    /**
     * A separately admitted recovery may reassert a settled deny that was reset to
     * its original default. This does not authorize ordinary enable/toggle writes,
     * new ownership, foreground leases, or interrupted transactions.
     */
    fun ownedDenyRepairError(record: Record?, key: String, uid: Int, expectedUid: Int,
        observed: Int, desired: Int): String? = when {
        uid < 0 || expectedUid != uid ->
            "Installation identity changed; owned deny recovery was refused [UID_UNRESOLVED]"
        record == null || record.keys.isEmpty() || key !in record.keys ->
            "No matching app ownership for deny recovery [UID_RULE_CONFLICT]"
        record.baseline != 0 || record.last != 2 || record.pending != null || record.leased ->
            "Deny recovery requires settled nonleased ownership [UID_RULE_CONFLICT]"
        observed != 0 || desired != 2 ->
            "Deny recovery only restores an owned default-to-deny rule [UID_RULE_CONFLICT]"
        else -> null
    }

    /** A UID is indivisible. A deny must never be lost because an alias was later in a batch. */
    fun mergedRule(rules: Collection<Int>): Int = if (2 in rules) 2 else 0

    /**
     * False proves that cancelling a request cannot abandon a journaled Hail write.
     * Check both identities: a reinstall may change the package UID, while a shared
     * UID may be journaled under another package. Legacy rows lack that proof.
     */
    fun hasOwnedRuleForKey(records: Map<Pair<Int, Int>, Record>, key: String, uid: Int?,
        packageAbsent: Boolean = false): Boolean? = when {
        records.any { (target, record) ->
            (uid != null && target.first == uid) ||
                record.keys.any { AppKey.packageOf(it) == AppKey.packageOf(key) }
        } -> true
        records.values.any { it.keys.isEmpty() } -> null
        uid == null && !packageAbsent && records.isNotEmpty() -> null
        else -> false
    }
}
