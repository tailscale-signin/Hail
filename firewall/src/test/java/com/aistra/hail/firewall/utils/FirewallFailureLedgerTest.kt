package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FirewallFailureLedgerTest {
    @Test fun anUnrelatedSuccessfulOperationKeepsUnresolvedEvidence() {
        val before = FirewallFailureLedger().record(mapOf("a" to "[UID_RULE_CONFLICT]"))
        val after = before.complete(setOf("b")).record(emptyMap())
        assertEquals(before, after)
        assertEquals(1, after.count)
    }

    @Test fun exactCompletionDoesNotClearASharedUidSiblingsClaim() {
        val before = FirewallFailureLedger().record(mapOf("owner" to "[UID_BATCH_READBACK]",
            "alias" to "[UID_RULE_CONFLICT]"))
        val after = before.complete(setOf("owner"))
        assertEquals(setOf("alias"), after.failures.keys)
        assertEquals(setOf("UID_RULE_CONFLICT"), after.failures.getValue("alias"))
    }

    @Test fun legacyUnknownEvidenceRequiresACompleteOperationToClear() {
        val legacy = FirewallFailureLedger(legacyUnclassifiedCount = 2)
        assertEquals(2, legacy.complete(setOf("a")).record(emptyMap()).count)
        assertEquals(0, legacy.record(emptyMap(), fullyResolved = true).count)
    }

    @Test fun storedReasonsContainOnlyFixedCategories() {
        val ledger = FirewallFailureLedger().record(mapOf("private.app" to
            "secret payload uid=12345 [UID_READBACK_UNAVAILABLE] [PRIVATE_TOKEN]"))
        assertEquals(setOf("UID_READBACK_UNAVAILABLE"), ledger.failures.getValue("private.app"))
        assertEquals(setOf("UID_READBACK_UNAVAILABLE"), ledger.diagnostics(setOf("private.app"), setOf("private.app")).pendingCategories)
    }

    @Test fun helperUpgradeDoesNotReopenConflictsOrUnrelatedTargets() {
        val ledger = FirewallFailureLedger().record(mapOf(
            "upgrade" to "[SHIZUKU_HELPER_UPGRADE_REQUIRED] [UID_READBACK_UNAVAILABLE]",
            "conflict" to "[SHIZUKU_HELPER_UPGRADE_REQUIRED] [UID_RULE_CONFLICT]",
            "gone" to "[SHIZUKU_HELPER_UPGRADE_REQUIRED]",
            "transient" to "[UID_READBACK_UNAVAILABLE]"))
        assertEquals(setOf("upgrade"), ledger.helperUpgradeTargets(setOf("upgrade", "conflict", "transient")))
    }

    @Test fun historicalAgeRequiresAMatchingKnownBootAndMonotonicTime() {
        assertEquals(FirewallDiagnosticHistory(true, 200), FirewallDiagnosticHistory.from(5, 100, 5, 300))
        assertEquals(FirewallDiagnosticHistory(false, null), FirewallDiagnosticHistory.from(5, 100, 6, 300))
        assertEquals(FirewallDiagnosticHistory(false, null), FirewallDiagnosticHistory.from(-1, 100, -1, 300))
        assertEquals(FirewallDiagnosticHistory(true, null), FirewallDiagnosticHistory.from(5, 301, 5, 300))
        assertEquals(FirewallDiagnosticHistory(true, null), FirewallDiagnosticHistory.from(5, -1, 5, 300))
    }
}
