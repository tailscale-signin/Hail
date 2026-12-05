package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FreezeFirewallPolicyTest {
    private val aliases = setOf("app.one", "app.alias")

    @Test fun scopedRetryKeepsPendingIntentWithoutClaimingUntrackedApps() {
        assertEquals(setOf("pending.app"), FreezeFirewallPolicy.retryKeys(
            setOf("verified.owner"), setOf("pending.app"),
            setOf("verified.owner", "pending.app", "untracked.app")))
    }

    @Test fun rebootRetriesAllOwnersUntilFreshVerification() {
        val owners = setOf("app.one", "app.alias")
        assertEquals(owners + "pending.app",
            FreezeFirewallPolicy.retryKeys(owners, setOf("pending.app"), emptySet()))
    }

    @Test fun verifiedOwnersDoNotAddUnrelatedWorkToPackageEvent() {
        val owners = setOf("app.one", "app.alias", "needs.verification")
        assertEquals(setOf("needs.verification"),
            FreezeFirewallPolicy.retryKeys(owners, setOf("app.one"), aliases))
        assertTrue(FreezeFirewallPolicy.retryKeys(aliases, emptySet(), aliases).isEmpty())
    }

    @Test fun existingManualDenyIsNotClaimedByFreeze() {
        assertFalse(FreezeFirewallPolicy.needsOwner(aliases, emptySet(), setOf("app.alias")))
    }

    @Test fun newlyFrozenAppOwnsRuleWithoutChangingUnrelatedManualRule() {
        assertTrue(FreezeFirewallPolicy.needsOwner(aliases, emptySet(), setOf("other.app")))
        assertTrue(FreezeFirewallPolicy.mayRelease(aliases, emptySet(), setOf("other.app")))
    }

    @Test fun sharedUidGetsIndependentFreezeReferences() {
        assertTrue(FreezeFirewallPolicy.needsOwner(aliases, setOf("app.one"), aliases))
        assertFalse(FreezeFirewallPolicy.mayRelease(aliases, setOf("app.alias"), emptySet()))
        assertTrue(FreezeFirewallPolicy.mayRelease(aliases, emptySet(), emptySet()))
    }

    @Test fun manualRuleAddedDuringFreezeSurvivesThaw() {
        assertFalse(FreezeFirewallPolicy.mayRelease(aliases, emptySet(), setOf("app.alias")))
    }

    @Test fun oldAutomaticRulesDoNotMasqueradeAsVerifiedAfterReboot() {
        val previous = setOf("app.one", "app.alias")
        val active = previous + "manual.app"
        assertEquals(setOf("manual.app"),
            FreezeFirewallPolicy.activeKeys(active, previous, emptySet(), setOf("manual.app")))
        assertEquals(active,
            FreezeFirewallPolicy.activeKeys(active, previous, previous, setOf("manual.app")))
        assertEquals(setOf("manual.app", "app.alias"),
            FreezeFirewallPolicy.activeKeys(active, previous, emptySet(), setOf("manual.app", "app.alias")))
    }
}
