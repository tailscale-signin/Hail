package com.aistra.hail.firewall.firewall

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

    /** A UID is indivisible. A deny must never be lost because an alias was later in a batch. */
    fun mergedRule(rules: Collection<Int>): Int = if (2 in rules) 2 else 0
}
