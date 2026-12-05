package com.aistra.hail.firewall.utils

/** Ownership decisions are made for the entire Android UID, not only the selected alias. */
internal object FreezeFirewallPolicy {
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
