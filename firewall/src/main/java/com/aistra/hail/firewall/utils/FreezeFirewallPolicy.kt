package com.aistra.hail.firewall.utils

/** Ownership decisions are made for the entire Android UID, not only the selected alias. */
internal object FreezeFirewallPolicy {
    data class ReconcileTargets(val frozen: Set<String>, val thawed: Set<String>, val unknown: Set<String>)

    /** Uncertain metadata never grants permission to acquire a deny; explicit releases remain separate. */
    fun reconcileTargets(tracked: Set<String>, frozen: Set<String>, thawed: Set<String>, unknown: Set<String>,
                         explicitReleases: Set<String>): ReconcileTargets {
        val uncertain = (unknown + frozen.intersect(thawed)).intersect(tracked) - explicitReleases
        return ReconcileTargets(
            frozen.intersect(tracked) - uncertain - explicitReleases,
            thawed.intersect(tracked) - uncertain - explicitReleases,
            uncertain
        )
    }

    fun mayRestoreChain(owners: Set<String>, confirmedFrozen: Set<String>, errors: Collection<String>): Boolean =
        owners.isNotEmpty() && confirmedFrozen.containsAll(owners) && FirewallRetryPolicy.mayRetry(errors)

    /** A missing/stale observation is not permission to replace a completed rule. */
    fun acquisitionCandidates(confirmedFrozen: Set<String>, pending: Set<String>, freshlyVerified: Set<String>): Set<String> =
        confirmedFrozen.intersect(pending) - freshlyVerified

    /** Kernel ownership expires at reboot; only a known boot transition creates replacement debt. */
    fun rebootAcquisitions(previousBoot: Int, currentBoot: Int, owners: Set<String>, explicitReleases: Set<String>): Set<String> =
        if (previousBoot >= 0 && currentBoot >= 0 && previousBoot != currentBoot) owners - explicitReleases
        else emptySet()

    fun retryKeys(owners: Set<String>, pending: Set<String>, verified: Set<String>): Set<String> =
        (owners + pending).filterTo(linkedSetOf()) { it !in verified || it !in owners }

    fun needsOwner(aliases: Set<String>, existingOwners: Set<String>, active: Set<String>): Boolean =
        aliases.any { it in existingOwners } || aliases.none { it in active }

    fun mayRelease(aliases: Set<String>, remainingOwners: Set<String>, manualTargets: Set<String>): Boolean =
        aliases.none { it in remainingOwners || it in manualTargets }

    fun activeKeys(active: Set<String>, previousAutomatic: Set<String>, verifiedAutomatic: Set<String>,
                   manualTargets: Set<String>): Set<String> =
        (active - previousAutomatic) + verifiedAutomatic + active.intersect(manualTargets)
}
