package com.aistra.hail.firewall.daemon

import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundLeaseDeadlineTest {
    @Test fun emptyLeaseSetDoesNotScheduleATimer() {
        assertEquals(-1L, SystemDaemon.nextLeaseDelay(emptyList(), 1000L))
    }

    @Test fun nearestFutureLeaseDeterminesTheDeadline() {
        assertEquals(250L, SystemDaemon.nextLeaseDelay(listOf(9000L, 1250L, 6000L), 1000L))
    }

    @Test fun expiredOrDueRestorationsRetryWithoutABusyLoop() {
        assertEquals(1000L, SystemDaemon.nextLeaseDelay(listOf(999L, 5000L), 1000L))
        assertEquals(1000L, SystemDaemon.nextLeaseDelay(listOf(1000L), 1000L))
    }
}
