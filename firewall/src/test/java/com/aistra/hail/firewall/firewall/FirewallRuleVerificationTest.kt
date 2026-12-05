package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import com.aistra.hail.firewall.utils.FirewallRetryPolicy
import org.junit.Test

class FirewallRuleVerificationTest {
    private val owned = FirewallOwnership.Record(0, 2, keys = setOf("app"))

    @Test fun disabledOrUnreadableChainNeverVerifiesADeny() {
        assertTrue(FirewallRuleVerification.chainError(Result.success(false), Result.success(false))!!.contains("[UID_CHAIN_READBACK]"))
        assertTrue(FirewallRuleVerification.chainError(Result.success(true), Result.success(false))!!.contains("observed=0"))
        assertTrue(FirewallRuleVerification.chainError(Result.failure(SecurityException()), Result.success(true))!!.contains("observed=UNKNOWN"))
        assertNull(FirewallRuleVerification.chainError(Result.success(true), Result.success(true)))
    }

    @Test fun observedDenyDoesNotGrantOwnershipToMissingOrDifferentIdentity() {
        assertTrue(FirewallRuleVerification.ruleError(null, "app", Result.success(2))!!.contains("[UID_RULE_CONFLICT]"))
        assertTrue(FirewallRuleVerification.ruleError(owned, "reinstalled", Result.success(2))!!.contains("[UID_RULE_CONFLICT]"))
        assertTrue(FirewallRuleVerification.ruleError(owned.copy(keys = emptySet()), "app", Result.success(2))!!.contains("[UID_RULE_CONFLICT]"))
    }

    @Test fun pendingAllowInvalidatesAnOldDenyEvenBeforeTheKernelChanges() {
        assertTrue(FirewallRuleVerification.ruleError(owned.copy(pending = 0), "app", Result.success(2))!!.contains("[UID_RULE_CONFLICT]"))
        assertTrue(FirewallRuleVerification.ruleError(owned.copy(last = 0), "app", Result.success(2))!!.contains("[UID_RULE_CONFLICT]"))
    }

    @Test fun freshMissingAndUnreadableRulesInvalidateCachedVerification() {
        assertTrue(FirewallRuleVerification.ruleError(owned, "app", Result.success(0))!!.contains("expected=2 observed=0 [UID_RULE_CONFLICT]"))
        assertTrue(FirewallRuleVerification.ruleError(owned, "app", Result.failure(IllegalStateException("[SNAPSHOT_READ_INCOMPLETE]")))!!
            .contains("observed=UNKNOWN [UID_READBACK_UNAVAILABLE]"))
        assertNull(FirewallRuleVerification.ruleError(owned, "app", Result.success(2)))
    }

    @Test fun verifiedLeaseExpiryIsOwnedButAStillOpenLeaseIsNotAnActiveDeny() {
        val leased = owned.copy(last = 0, leased = true)
        assertNull(FirewallRuleVerification.ruleError(leased, "app", Result.success(2)))
        assertTrue(FirewallRuleVerification.ruleError(leased, "app", Result.success(0))!!.contains("[UID_BATCH_READBACK]"))
    }

    @Test fun pendingOwnedDenyCanBeObservedWithoutCompletingItsJournalTransaction() {
        val pending = owned.copy(last = 0, pending = 2)
        assertNull(FirewallRuleVerification.ruleError(pending, "app", Result.success(2)))
        assertEquals(2, pending.pending)
    }

    @Test fun externalRuleDriftIsAConflictButPendingAndLeasedBaselineRemainUnverified() {
        val conflict = checkNotNull(FirewallRuleVerification.ruleError(owned, "app", Result.success(0)))
        assertTrue(conflict.contains("[UID_RULE_CONFLICT]"))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf(conflict)))
        for (record in listOf(owned.copy(last = 0, pending = 2), owned.copy(last = 0, leased = true))) {
            val pending = checkNotNull(FirewallRuleVerification.ruleError(record, "app", Result.success(0)))
            assertTrue(pending.contains("[UID_BATCH_READBACK]"))
            assertFalse(pending.contains("[UID_RULE_CONFLICT]"))
            assertTrue(FirewallRetryPolicy.mayRetry(listOf(pending)))
        }
    }

    @Test fun permissionAndCapabilityFailuresNeverBecomeRetryableReadbackMismatches() {
        val denied = Result.failure<Boolean>(IllegalStateException("read failed", SecurityException("private data")))
        val chain = checkNotNull(FirewallRuleVerification.chainError(denied, Result.success(true)))
        assertTrue(chain.contains("[SNAPSHOT_PERMISSION]"))
        assertFalse(chain.contains("private data"))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf(chain)))
        val rule = checkNotNull(FirewallRuleVerification.ruleError(owned, "app",
            Result.failure(IllegalStateException("Shizuku permission is not granted"))))
        assertTrue(rule.contains("[SNAPSHOT_PERMISSION]"))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf(rule)))
        val unavailable = checkNotNull(FirewallRuleVerification.ruleError(owned, "app", Result.failure(NoSuchMethodException())))
        assertTrue(unavailable.contains("[UID_CAPABILITY_UNAVAILABLE]"))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf(unavailable)))
    }

    @Test fun typedBackendFailuresSurviveFreshVerificationWithoutRawDetails() {
        val error = checkNotNull(FirewallRuleVerification.ruleError(owned, "app",
            Result.failure(IllegalStateException("private package [SHIZUKU_BIND_TIMEOUT]"))))
        assertTrue(error.contains("[SHIZUKU_BIND_TIMEOUT]"))
        assertFalse(error.contains("private package"))
        assertTrue(FirewallRetryPolicy.mayRetry(listOf(error)))
    }

}
