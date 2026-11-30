package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FreezeFirewallPolicyTest {
    private val aliases = setOf("app.one", "app.alias")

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
