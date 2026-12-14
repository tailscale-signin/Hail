package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class FirewallDiagnosticVerificationTest {
    @Test fun explainsDifferentPackageUidAndRuleUnitsWithoutDeletingRecoveryRecords() {
        val shared = FirewallOwnership.Record(0, 2, keys = setOf("one", "two"))
        val records = mapOf((10001 to 9) to shared, (10001 to 12) to shared,
            (10002 to 9) to shared.copy(keys = emptySet()),
            (10003 to 9) to shared.copy(pending = 0),
            (10004 to 9) to shared.copy(leased = true),
            (10005 to 9) to shared.copy(last = 0))
        val counts = FirewallDiagnosticVerification.counts(records)
        assertEquals(6, counts["journalRecords"])
        assertEquals(5, counts["uniqueUids"])
        assertEquals(2, counts["packageOwnerKeys"])
        assertEquals(2, counts["settledDenyRules"])
        assertEquals(1, counts["NO_PACKAGE_OWNERS"])
        assertEquals(1, counts["PENDING_MUTATION"])
        assertEquals(1, counts["TEMPORARY_LEASE"])
        assertEquals(1, counts["NOT_A_SETTLED_DENY"])
        assertEquals(6, records.size)
    }

    @Test fun freshExportNeverTreatsPendingLeasedOrReleasedRowsAsSettledProtection() {
        val deny = FirewallOwnership.Record(0, 2, keys = setOf("com.example.app"))
        val rows = mapOf((10001 to 9) to deny,
            (10002 to 9) to deny.copy(pending = 0),
            (10003 to 9) to deny.copy(leased = true),
            (10004 to 9) to deny.copy(last = 0),
            (10005 to 9) to deny.copy(keys = emptySet()),
            (10001 to 12) to deny)
        assertEquals(listOf(10001 to 9, 10001 to 12), FirewallDiagnosticVerification.targets(rows))
        assertEquals(6, rows.size)
        assertEquals(0, rows[10002 to 9]?.pending)
        assertTrue(rows[10003 to 9]?.leased == true)
    }
}
