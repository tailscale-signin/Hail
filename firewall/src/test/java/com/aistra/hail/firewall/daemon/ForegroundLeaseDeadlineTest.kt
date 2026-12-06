package com.aistra.hail.firewall.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundLeaseDeadlineTest {
    @Test fun systemAndReservedUidsCannotReceiveImplicitForegroundAccess() {
        for (uid in listOf(-1, 0, 999, 1000, 9999, 1001000, 1009999)) {
            // The privileged boundary must refuse before platform/binder access,
            // deadline scheduling, lease registration or any firewall mutation.
            val failure = assertThrows(IllegalArgumentException::class.java) {
                SystemDaemon.applyForegroundLease(null, null, 9, uid, "0:example.foreground", Long.MAX_VALUE)
            }
            assertTrue(failure.message.orEmpty().contains("[UID_NOT_BLOCKABLE]"))
        }
    }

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
