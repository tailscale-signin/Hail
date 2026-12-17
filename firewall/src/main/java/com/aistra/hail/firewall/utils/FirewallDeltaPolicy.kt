package com.aistra.hail.firewall.utils

/** Shared selection/ownership planning for UI, notification and receiver deltas. */
internal object FirewallDeltaPolicy {
    fun selection(current: Set<String>, aliases: Collection<String>, block: Boolean, whitelist: Boolean): Set<String> =
        if (block != whitelist) current + aliases else current - aliases.toSet()

    /** The independent-owner set already contains every freshly resolved shared-UID alias. */
    fun mutableTargets(requested: List<String>, protected: Set<String>, cancelled: Set<String>): List<String> =
        requested.filterNot { it in protected || it in cancelled }
}
