package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class ManualFirewallPolicyTest {
    @Test fun partialResultsPreserveRequestedPolicyAndPendingTargets() {
        val requested = ManualFirewallPolicy().request(setOf("one", "two"), emptySet())
        val partial = requested.complete(setOf("one"), emptySet())
        assertEquals(setOf("one", "two"), partial.requested)
        assertEquals(setOf("one"), partial.verified)
        assertEquals(setOf("two"), partial.pendingBlocks)
        assertEquals(FirewallProtectionState.PARTIAL, partial.protection(true, false))
    }

    @Test fun pendingRequestsAreNeverVerifiedEvidence() {
        val pending = ManualFirewallPolicy().request(setOf("one"), emptySet())
        assertTrue(pending.verified.isEmpty())
        assertEquals(FirewallProtectionState.FAILED, pending.protection(true, false))
        assertEquals(FirewallProtectionState.RECOVERING, pending.protection(true, true))
    }

    @Test fun recheckingRuleInvalidatesOldSuccessUntilFreshCompletion() {
        val verified = ManualFirewallPolicy().request(setOf("one"), emptySet()).complete(setOf("one"), emptySet())
        val retry = verified.request(setOf("one"), emptySet())
        assertTrue(retry.verified.isEmpty())
        assertEquals(setOf("one"), retry.pendingBlocks)
        assertEquals(FirewallProtectionState.PROTECTED, retry.complete(setOf("one"), emptySet()).protection(true, false))
    }

    @Test fun stopCancelsPendingDeniesAndKeepsUnverifiedCleanup() {
        val partial = ManualFirewallPolicy().request(setOf("one", "two"), emptySet()).complete(setOf("one"), emptySet())
        val stopped = partial.request(emptySet(), setOf("one", "two"), replace = true)
        assertTrue(stopped.requested.isEmpty())
        assertTrue(stopped.pendingBlocks.isEmpty())
        assertTrue(stopped.verified.isEmpty())
        assertEquals(setOf("one", "two"), stopped.pendingAllows)
        assertEquals(FirewallProtectionState.FAILED, stopped.protection(false, false))
        assertEquals(FirewallProtectionState.DISABLED, stopped.complete(emptySet(), setOf("one", "two")).protection(false, false))
    }

    @Test fun newDenySupersedesOnlyItsOwnPendingAllow() {
        val pending = ManualFirewallPolicy(pendingAllows = setOf("one", "two"))
        val next = pending.request(setOf("one"), emptySet())
        assertEquals(setOf("one"), next.pendingBlocks)
        assertEquals(setOf("two"), next.pendingAllows)
    }

    @Test fun separateProfileKeysRemainIndependent() {
        val requested = ManualFirewallPolicy().request(setOf("app", "10:app"), emptySet())
        val partial = requested.complete(setOf("app"), emptySet())
        assertEquals(setOf("10:app"), partial.pendingBlocks)
        assertEquals(setOf("app"), partial.verified)
    }

    @Test fun retriesAreBoundedAndRestrictedToTransientErrors() {
        assertEquals(listOf(250L, 1_000L, 3_000L), FirewallRetryPolicy.delaysMs)
        assertTrue(FirewallRetryPolicy.mayRetry(listOf("Error [UID_BATCH_READBACK]")))
        assertTrue(FirewallRetryPolicy.mayRetry(listOf("Error [UID_READBACK_UNAVAILABLE]")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("Error [UID_RULE_CONFLICT]")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("Error [UID_CAPABILITY_UNAVAILABLE]")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("Error [POLICY_STORE_FAILED]")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("unresolved-uid")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("Error [UID_BATCH_READBACK]", "permission denied")))
        assertFalse(FirewallRetryPolicy.mayRetry(emptyList()))
    }
}
