package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FirewallRecoveryDiagnosticsTest {
    @Test fun capabilityRecoveryAndUnsupportedUidRemainSeparate() {
        val ledger = FirewallFailureLedger().record(mapOf(
            "oldHelper" to "[SHIZUKU_HELPER_UPGRADE_REQUIRED] [UID_READBACK_UNAVAILABLE]",
            "systemUid" to "[UID_NOT_BLOCKABLE]",
            "transient" to "[UID_READBACK_UNAVAILABLE]",
            "conflict" to "[SHIZUKU_HELPER_UPGRADE_REQUIRED] [UID_RULE_CONFLICT]"))
        val diagnostic = ledger.diagnostics(setOf("oldHelper", "systemUid", "transient", "conflict"), setOf("transient"))
        assertEquals(1, diagnostic.capabilityUpgradeTargets)
        assertEquals(1, diagnostic.unsupportedTargets)
        assertEquals(1, diagnostic.retryableTargets)
    }
}
