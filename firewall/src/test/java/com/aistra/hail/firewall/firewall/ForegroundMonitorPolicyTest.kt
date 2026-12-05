package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundMonitorPolicyTest {
    @Test fun freshHelperHeartbeatsSuppressDuplicateForegroundQueries() {
        for (now in 3_000L..30_000L step 3_000L) {
            assertFalse(ForegroundMonitorPolicy.needsProbe(true, now, now))
            assertFalse(ForegroundMonitorPolicy.needsProbe(true, now, now + 2_999L))
        }
    }

    @Test fun missingAndStaleWatchersFallBackBeforeAHelperLeaseExpires() {
        assertTrue(ForegroundMonitorPolicy.needsProbe(false, 1_000, 1_001))
        assertTrue(ForegroundMonitorPolicy.needsProbe(true, -1, 0))
        assertTrue(ForegroundMonitorPolicy.needsProbe(true, 1_000, 6_000))
        assertTrue(ForegroundMonitorPolicy.WATCHDOG_MS < 10_000)
        assertTrue(ForegroundMonitorPolicy.needsProbe(true, 2_000, 1_999))
    }

    @Test fun heartbeatsDoNotPostponeTheIndependentRecoveryDeadline() {
        assertEquals(1_000L, ForegroundMonitorPolicy.nextDelay(29_000, 0, 29_000))
        assertEquals(1L, ForegroundMonitorPolicy.nextDelay(30_000, 0, 30_000))
        assertEquals(2_000L, ForegroundMonitorPolicy.nextDelay(0, 0, 3_000))
        assertEquals(5_000L, ForegroundMonitorPolicy.nextDelay(-1, -1, 0))
    }

    @Test fun focusLossAndPolicyChangesBypassDuplicateSuppression() {
        assertFalse(ForegroundMonitorPolicy.needsFocusUpdate(true, true, true, 0, 1_999))
        assertTrue(ForegroundMonitorPolicy.needsFocusUpdate(true, true, true, 0, 2_000))
        assertTrue(ForegroundMonitorPolicy.needsFocusUpdate(false, true, true, 0, 1))
        assertTrue(ForegroundMonitorPolicy.needsFocusUpdate(false, false, false, 0, 1))
        assertFalse(ForegroundMonitorPolicy.needsFocusUpdate(false, false, true, 0, 29_999))
        assertTrue(ForegroundMonitorPolicy.needsFocusUpdate(false, false, true, 0, 30_000))
    }
}
