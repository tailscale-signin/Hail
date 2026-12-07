package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class FirewallObservationFenceTest {
    @Test fun backendReconnectCannotReuseEarlierReadback() {
        val earlier = FirewallObservationFence.Epoch(5, 10)
        assertTrue(FirewallObservationFence.sameEpoch(earlier, earlier.copy()))
        assertFalse(FirewallObservationFence.sameEpoch(earlier, earlier.copy(connectionGeneration = 6)))
    }

    @Test fun replacementHelperWithinSameConnectionCannotReuseEarlierReadback() {
        val earlier = FirewallObservationFence.Epoch(5, 10)
        assertFalse(FirewallObservationFence.sameEpoch(earlier, earlier.copy(helperPublication = 11)))
    }

    @Test fun missingBindingIsNotEvidence() {
        assertFalse(FirewallObservationFence.sameEpoch(null, null))
        assertFalse(FirewallObservationFence.sameEpoch(FirewallObservationFence.Epoch(5, 10), null))
    }

    @Test fun changedOrMissingPackageUidCannotVerifyOldRule() {
        assertTrue(FirewallObservationFence.sameUid(10001, 10001))
        assertFalse(FirewallObservationFence.sameUid(10001, 10002))
        assertFalse(FirewallObservationFence.sameUid(10001, 1010001))
        assertFalse(FirewallObservationFence.sameUid(10001, null))
        assertFalse(FirewallObservationFence.sameUid(-1, -1))
    }
}
