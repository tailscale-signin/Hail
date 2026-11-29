package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class FirewallOwnershipTest {
    @Test fun foreignDenyIsNeverClearedOrClaimed() {
        assertNotNull(FirewallOwnership.error(null, 2, 0))
        assertNotNull(FirewallOwnership.error(null, 2, 2))
        assertNull(FirewallOwnership.error(null, 0, 2))
    }

    @Test fun confirmedOwnRuleCanBeRestoredButUnexpectedReplacementCannot() {
        val record = FirewallOwnership.Record(baseline = 0, last = 2)
        assertNull(FirewallOwnership.error(record, 2, 0))
        // Another writer already restored default: no destructive action needed.
        assertNull(FirewallOwnership.error(record, 0, 0))
        assertNotNull(FirewallOwnership.error(record, 0, 2))
    }

    @Test fun interruptedWriteAcceptsEitherBeforeOrIntendedState() {
        val pending = FirewallOwnership.Record(baseline = 0, last = 0, pending = 2)
        assertTrue(pending.accepts(0))
        assertTrue(pending.accepts(2))
        assertFalse(pending.accepts(7))
    }

    @Test fun helperExpiryIsRecognizedAsOwnedDeny() {
        val lease = FirewallOwnership.Record(0, 0, leased = true)
        assertNull(FirewallOwnership.error(lease, 2, 0))
        assertNull(FirewallOwnership.error(lease, 2, 2))
        assertNotNull(FirewallOwnership.error(lease.copy(leased = false), 2, 0))
    }

    @Test fun sharedUidDenyWinsRegardlessOfAliasOrdering() {
        assertEquals(2, FirewallOwnership.mergedRule(listOf(0, 2)))
        assertEquals(2, FirewallOwnership.mergedRule(listOf(2, 0)))
        assertEquals(0, FirewallOwnership.mergedRule(listOf(0, 0)))
    }
}
