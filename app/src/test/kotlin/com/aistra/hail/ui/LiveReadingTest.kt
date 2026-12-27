package com.aistra.hail.ui

import com.aistra.hail.ui.main.LiveReading
import org.junit.Assert.*
import org.junit.Test

class LiveReadingTest {
    private val token = "a".repeat(32)
    private val other = "b".repeat(32)
    private val gate = LiveReading()

    @Test fun closedByDefaultAndRejectsWrongRequest() {
        assertNull(gate.request(token, 500L))
        gate.allow(500L)
        assertNull(gate.request("x".repeat(32), 505L))
        val ticket = requireNotNull(gate.request(token, 506L))
        assertNull(gate.request(other, 507L))
        gate.publish(ticket, "record", 508L)
        assertNull(gate.take(other, 509L))
        assertEquals("record", gate.take(token, 510L))
        assertNull(gate.take(token, 511L))
    }

    @Test fun retrySupersedesSlowRequestWithoutReturningItsResult() {
        gate.allow(0L)
        val first = requireNotNull(gate.request(token, 1L))
        assertNull(gate.request(token, 10_000L))
        val retry = requireNotNull(gate.request(other, 10_001L))
        gate.publish(first, "delayed", 10_002L)
        assertNull(gate.take(token, 10_003L))
        assertNull(gate.take(other, 10_004L))
        gate.publish(retry, "new", 10_005L)
        assertEquals("new", gate.take(other, 10_006L))
    }

    @Test fun noCachedResponseAfterStopOrNewConsent() {
        gate.allow(0L)
        val old = requireNotNull(gate.request(token, 1L))
        gate.discard()
        val new = requireNotNull(gate.request(token, 2L))
        gate.publish(old, "old", 3L)
        assertNull(gate.take(token, 4L))
        gate.publish(new, "new", 5L)
        gate.revoke()
        assertNull(gate.take(token, 6L))
        gate.allow(7L)
        assertNull(gate.take(token, 8L))
    }

    @Test fun staleAndOversizeReadingsFailClosed() {
        gate.allow(100L)
        val ticket = requireNotNull(gate.request(token, 101L))
        gate.publish(ticket, "x".repeat(8193), 105L)
        assertNull(gate.take(token, 111L))
        gate.publish(ticket, "late", 12102L)
        assertNull(gate.take(token, 12103L))
        val last = requireNotNull(gate.request(other, 900099L))
        gate.publish(last, "valid", 900099L)
        assertNull(gate.take(other, 900100L))
        assertFalse(gate.allowed(900101L))
    }
}
