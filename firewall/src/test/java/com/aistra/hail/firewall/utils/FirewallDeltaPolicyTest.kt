package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FirewallDeltaPolicyTest {
    @Test fun notificationAllowUsesCurrentWhitelistSelectionMeaning() {
        val current = setOf("unrelated")
        val aliases = listOf("target", "sibling")
        assertEquals(setOf("unrelated", "target", "sibling"),
            FirewallDeltaPolicy.selection(current, aliases, block = false, whitelist = true))
        assertEquals(setOf("unrelated"), FirewallDeltaPolicy.selection(current + aliases, aliases,
            block = false, whitelist = false))
    }

    @Test fun automaticOrLockdownSiblingProtectsEveryAliasFromAllowDispatch() {
        val targets = listOf("target", "sharedUidSibling", "independent")
        val protectedAliases = setOf("target", "sharedUidSibling")
        assertEquals(listOf("independent"), FirewallDeltaPolicy.mutableTargets(targets, protectedAliases, emptySet()))
    }

    @Test fun cancelledUnownedDebtDoesNotCreateAWriteOrTouchAnotherSelection() {
        assertTrue(FirewallDeltaPolicy.mutableTargets(listOf("absent"), emptySet(), setOf("absent")).isEmpty())
        assertEquals(setOf("other"), FirewallDeltaPolicy.selection(setOf("other", "absent"), listOf("absent"),
            block = false, whitelist = false))
    }
}
