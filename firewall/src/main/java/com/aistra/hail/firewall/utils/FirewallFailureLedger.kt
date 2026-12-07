package com.aistra.hail.firewall.utils

/** Saved failure evidence is separate from the outcome of the latest scoped operation. */
internal data class FirewallFailureLedger(
    val failures: Map<String, Set<String>> = emptyMap(),
    val legacyUnclassifiedCount: Int = 0
) {
    val count: Int get() = failures.size + legacyUnclassifiedCount.coerceAtLeast(0)

    fun complete(keys: Set<String>): FirewallFailureLedger = copy(failures = failures - keys)

    fun record(errors: Map<String, String>, fullyResolved: Boolean = false): FirewallFailureLedger {
        val retained = if (fullyResolved) emptyMap() else failures
        return FirewallFailureLedger(retained + errors.mapValues { FirewallFailureCategories.of(listOf(it.value)) },
            if (fullyResolved) 0 else legacyUnclassifiedCount)
    }

    /** The old helper is the only permanent failure this capability transition resolves. */
    fun helperUpgradeTargets(pending: Set<String>): Set<String> = failures.filter { (key, categories) ->
        key in pending && "SHIZUKU_HELPER_UPGRADE_REQUIRED" in categories &&
            (categories - "SHIZUKU_HELPER_UPGRADE_REQUIRED").let { remaining ->
                remaining.isEmpty() || FirewallRetryPolicy.mayRetry(remaining.map { "[$it]" })
            }
    }.keys

    /** Reopen only existing requests whose saved categories are all safe transient
     * failures. A backend transition cannot make an ownership conflict safe.
     */
    fun transientTargets(pending: Set<String>): Set<String> = failures.filter { (key, categories) ->
        key in pending && FirewallRetryPolicy.mayRetry(categories.map { "[$it]" })
    }.keys

    fun diagnostics(pending: Set<String>, retryable: Set<String>): FirewallPendingDiagnostics {
        val unknown = pending.count { key -> failures[key].isNullOrEmpty() || failures[key] == setOf("UNCLASSIFIED") }
        return FirewallPendingDiagnostics(
            retryable.intersect(pending).size,
            unknown,
            count,
            failures.filterKeys { it in pending }.values.flatten().toSet() +
                if (unknown > 0) setOf("UNCLASSIFIED") else emptySet(),
            failures.values.flatten().toSet() +
                if (legacyUnclassifiedCount > 0) setOf("UNCLASSIFIED") else emptySet(),
            helperUpgradeTargets(pending).size,
            pending.count { "UID_NOT_BLOCKABLE" in failures[it].orEmpty() }
        )
    }
}

/** Counts describe saved policy evidence, not a new network readback. */
data class FirewallPendingDiagnostics(
    val retryableTargets: Int = 0,
    val unclassifiedTargets: Int = 0,
    val outstandingFailures: Int = 0,
    val pendingCategories: Set<String> = emptySet(),
    val outstandingCategories: Set<String> = emptySet(),
    val capabilityUpgradeTargets: Int = 0,
    val unsupportedTargets: Int = 0
)

internal data class FirewallDiagnosticHistory(val currentBoot: Boolean, val ageMs: Long?) {
    companion object {
        fun from(savedBoot: Int, savedAt: Long, currentBoot: Int, now: Long): FirewallDiagnosticHistory {
            val sameBoot = savedBoot >= 0 && currentBoot >= 0 && savedBoot == currentBoot
            return FirewallDiagnosticHistory(sameBoot,
                if (sameBoot && savedAt >= 0 && now >= savedAt) now - savedAt else null)
        }
    }
}
