package com.aistra.hail.firewall.firewall

/** An unavailable identity never matches, even if both observations are missing. */
internal object FirewallObservationFence {
    data class Epoch(val connectionGeneration: Long, val helperPublication: Long)

    fun sameEpoch(expected: Epoch?, observed: Epoch?): Boolean =
        expected != null && observed != null && expected == observed

    fun sameUid(expected: Int, observed: Int?): Boolean =
        expected >= 0 && observed != null && observed >= 0 && expected == observed
}
