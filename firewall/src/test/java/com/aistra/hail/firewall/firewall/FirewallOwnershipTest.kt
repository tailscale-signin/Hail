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

    @Test fun neverAppliedResolvedOrMissingRequestCanBeCancelled() {
        val records = mapOf((10001 to 9) to FirewallOwnership.Record(0, 2, keys = setOf("other.app")))
        assertEquals(false, FirewallOwnership.hasOwnedRuleForKey(records, "unapplied.app", 1000))
        assertEquals(false, FirewallOwnership.hasOwnedRuleForKey(records, "missing.app", null, packageAbsent = true))
        assertEquals(false, FirewallOwnership.hasOwnedRuleForKey(emptyMap(), "unapplied.app", 1000))
        assertEquals(false, FirewallOwnership.hasOwnedRuleForKey(emptyMap(), "missing.app", null))
    }

    @Test fun sharedUidOrReinstalledPackageCannotAbandonOwnedCleanup() {
        val records = mapOf((10001 to 12) to FirewallOwnership.Record(0, 0, pending = 2,
            keys = setOf("original.app")))
        assertEquals(true, FirewallOwnership.hasOwnedRuleForKey(records, "shared.alias", 10001))
        assertEquals(true, FirewallOwnership.hasOwnedRuleForKey(records, "original.app", 10002))
        assertEquals(true, FirewallOwnership.hasOwnedRuleForKey(records, "original.app", null))
        assertEquals(true, FirewallOwnership.hasOwnedRuleForKey(records, "original.app", null, packageAbsent = true))
        assertEquals(true, FirewallOwnership.hasOwnedRuleForKey(records, "10:original.app", 1010002))
    }

    @Test fun anonymousLegacyOrLeasedRecordsCannotBeTreatedAsUnowned() {
        val legacy = mapOf((10001 to 9) to FirewallOwnership.Record(0, 2))
        assertNull(FirewallOwnership.hasOwnedRuleForKey(legacy, "unknown.app", 10002))
        assertNull(FirewallOwnership.hasOwnedRuleForKey(legacy, "missing.app", null))
        assertNull(FirewallOwnership.hasOwnedRuleForKey(legacy, "missing.app", null, packageAbsent = true))
        assertEquals(true, FirewallOwnership.hasOwnedRuleForKey(legacy, "shared.alias", 10001))
        val leased = mapOf((10001 to 9) to FirewallOwnership.Record(0, 0, leased = true,
            keys = setOf("leased.app")))
        assertEquals(true, FirewallOwnership.hasOwnedRuleForKey(leased, "leased.app", 10001))
    }

    @Test fun unresolvedAliasCannotBeProvedUnownedFromDifferentPackageNames() {
        val records = mapOf((10001 to 9) to FirewallOwnership.Record(0, 2, keys = setOf("original.app")))
        assertNull(FirewallOwnership.hasOwnedRuleForKey(records, "unresolved.alias", null))
        assertNull(FirewallOwnership.hasOwnedRuleForKey(records, "10:unresolved.alias", null))
    }

    @Test fun explicitOwnedDenyRepairAcceptsOnlyTheOriginalDefaultReset() {
        val record = FirewallOwnership.Record(0, 2, keys = setOf("owned.app"))
        assertNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", 10001, 10001, 0, 2))
        // Regular enable/toggle operations retain their external-writer protection.
        assertNotNull(FirewallOwnership.error(record, 0, 2))
        assertEquals(setOf("owned.app"), record.keys)
        assertNull(record.pending)
    }

    @Test fun ownedDenyRepairCannotClaimForeignOrAnonymousRules() {
        val anonymous = FirewallOwnership.Record(0, 2)
        val otherOwner = anonymous.copy(keys = setOf("other.app"))
        for (record in listOf(null, anonymous, otherOwner)) {
            assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", 10001, 10001, 0, 2))
            assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", 10001, 10001, 2, 2))
        }
    }

    @Test fun ownedDenyRepairKeepsPackageAndAndroidProfileIdentity() {
        val record = FirewallOwnership.Record(0, 2, keys = setOf("owned.app", "shared.app"))
        assertNull(FirewallOwnership.ownedDenyRepairError(record, "shared.app", 10001, 10001, 0, 2))
        assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "new.shared.app", 10001, 10001, 0, 2))
        assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "10:owned.app", 1010001, 1010001, 0, 2))
        assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", 10002, 10001, 0, 2))
        assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", 10001, -1, 0, 2))
        assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", -1, -1, 0, 2))
    }

    @Test fun ownedDenyRepairRefusesInterruptedOrLeasedOwnership() {
        val settled = FirewallOwnership.Record(0, 2, keys = setOf("owned.app"))
        for (record in listOf(settled.copy(pending = 0), settled.copy(pending = 2), settled.copy(leased = true),
                settled.copy(last = 0), settled.copy(baseline = 2))) {
            assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", 10001, 10001, 0, 2))
        }
    }

    @Test fun ownedDenyRepairNeverClearsRulesOrTouchesUnknownState() {
        val record = FirewallOwnership.Record(0, 2, keys = setOf("owned.app"))
        for (observed in listOf(-1, 1, 2, 7)) {
            assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", 10001, 10001, observed, 2))
        }
        for (desired in listOf(-1, 0, 1, 7)) {
            assertNotNull(FirewallOwnership.ownedDenyRepairError(record, "owned.app", 10001, 10001, 0, desired))
        }
    }
}
