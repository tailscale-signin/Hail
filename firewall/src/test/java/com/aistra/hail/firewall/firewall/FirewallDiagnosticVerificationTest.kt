package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class FirewallDiagnosticVerificationTest {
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
