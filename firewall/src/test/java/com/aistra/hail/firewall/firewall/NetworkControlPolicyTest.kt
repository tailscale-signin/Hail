package com.aistra.hail.firewall.firewall

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkControlPolicyTest {
    @Test fun uidEngineNeverOffersIndependentTransportOrDestinationMutation() {
        NetworkScope.entries.forEach { assertFalse(NetworkControlPolicy.canSetIndependently(it)) }
    }

    @Test fun broadUidRuleDoesNotClaimCombinedLanAndLoopbackIsolation() {
        assertFalse(NetworkControlPolicy.coveredByUidPolicy(NetworkScope.LOCAL, false))
        assertFalse(NetworkControlPolicy.coveredByUidPolicy(NetworkScope.LOCAL, true))
    }

    @Test fun meteredRuleDoesNotClaimAllWifiOrVpnTrafficIsCovered() {
        assertTrue(NetworkControlPolicy.coveredByUidPolicy(NetworkScope.MOBILE, true))
        assertFalse(NetworkControlPolicy.coveredByUidPolicy(NetworkScope.WIFI, true))
        assertFalse(NetworkControlPolicy.coveredByUidPolicy(NetworkScope.VPN, true))
    }
}
