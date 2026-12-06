package com.aistra.hail.firewall.utils

/** Ownership decisions are made for the entire Android UID, not only the selected alias. */
internal object FreezeFirewallPolicy {
    data class ReconcileTargets(val frozen: Set<String>, val thawed: Set<String>, val unknown: Set<String>)

    /** An Off request authorizes only cleanup, even when package state cannot be read. */
    fun automaticCleanupTargets(automaticEnabled: Boolean, owners: Set<String>, pending: Set<String>,
                                automaticReleases: Set<String>, explicitReleases: Set<String>): Set<String> =
        (if (automaticEnabled) automaticReleases else owners + pending + automaticReleases) - explicitReleases

    /** Events queued before a preference change cannot acquire a new automatic rule. */
    fun mayAcquireAutomatic(automaticEnabled: Boolean, requestedRevision: Long, currentRevision: Long): Boolean =
        automaticEnabled && requestedRevision == currentRevision

    /** Pending manual intent survives a failed activation even before the legacy enabled flag is set. */
    fun retainedManualTargets(effective: Set<String>, intent: Boolean, requested: Set<String>,
                              pendingBlocks: Set<String>, pendingAllows: Set<String>): Set<String> =
        (effective + (if (intent) requested + pendingBlocks else emptySet())) - pendingAllows

    /** Missing UID metadata is distinct from an intentional exclusion of a known protected UID. */
    fun eligibilityError(frozen: Boolean, uid: Int?, protectedAlias: Boolean, blockable: Boolean): String? = when {
        protectedAlias -> "This UID cannot be firewalled safely [UID_NOT_BLOCKABLE]"
        frozen && uid == null -> "Could not resolve firewall UID [UID_UNRESOLVED]"
        !blockable -> "This UID cannot be firewalled safely [UID_NOT_BLOCKABLE]"
        frozen && !AppIds.isImplicitlyBlockable(requireNotNull(uid)) ->
            "System UID is excluded from automatic freeze blocking [UID_NOT_BLOCKABLE]"
        else -> null
    }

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
    fun rebootAcquisitions(previousBoot: Int, currentBoot: Int, owners: Set<String>, explicitReleases: Set<String>,
                           automaticEnabled: Boolean = true): Set<String> =
        if (automaticEnabled && previousBoot >= 0 && currentBoot >= 0 && previousBoot != currentBoot) owners - explicitReleases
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
