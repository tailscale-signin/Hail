package com.aistra.hail.firewall.utils

import com.aistra.hail.firewall.shizuku.HelperMigrationPolicy
import org.junit.Assert.*
import org.junit.Test

class BackendRecoveryClassificationTest {
    @Test fun savedTransientFallbackCategoriesRoundTrip() {
        assertEquals(setOf("BACKEND_UNAVAILABLE", "READBACK_FAILED"), FirewallFailureCategories.of(
            listOf("[BACKEND_UNAVAILABLE]", "[READBACK_FAILED]")))
        assertTrue(FirewallRetryPolicy.mayRetry(listOf("[BACKEND_UNAVAILABLE]", "[READBACK_FAILED]")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("[BACKEND_UNAVAILABLE] [OWNERSHIP_CONFLICT]")))
    }

    @Test fun onlyAuthorizedTransientPendingRequestsAreRearmed() {
        val ledger = FirewallFailureLedger().record(mapOf(
            "retry" to "[BACKEND_UNAVAILABLE]",
            "permanent" to "[UID_NOT_BLOCKABLE]",
            "conflict" to "[BACKEND_UNAVAILABLE] [OWNERSHIP_CONFLICT]",
            "completed" to "[READBACK_FAILED]",
            "legacy" to "[SHIZUKU_HELPER_UPGRADE_REQUIRED]"))
        assertEquals(setOf("retry"), ledger.transientTargets(setOf("retry", "permanent", "conflict", "legacy")))
    }

    @Test fun compatibleRetainedHelperDoesNotNeedAnotherProtocolUpgrade() {
        assertFalse(HelperMigrationPolicy.supportsSystemUidRules(4710))
        assertTrue(HelperMigrationPolicy.supportsSystemUidRules(4711))
        assertTrue(HelperMigrationPolicy.supportsSystemUidRules(4712))
        assertTrue(HelperMigrationPolicy.supportsSystemUidRules(HelperMigrationPolicy.CURRENT_VERSION))
        assertFalse(HelperMigrationPolicy.supportsSystemUidRules(null))
    }
}
