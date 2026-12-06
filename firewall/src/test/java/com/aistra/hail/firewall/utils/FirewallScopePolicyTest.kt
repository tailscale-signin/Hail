package com.aistra.hail.firewall.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirewallScopePolicyTest {
    @Test fun scopeEditDoesNotCancelAPendingPerAppOff() {
        assertEquals(setOf("still.on"), FirewallScopePolicy.migrationTargets(true,
            setOf("still.on", "turning.off"), setOf("turning.off"), setOf("turning.off")))
    }

    @Test fun globalOffPreventsScopeEditFromReacquiringOldRequests() {
        assertTrue(FirewallScopePolicy.migrationTargets(false,
            setOf("old.request"), setOf("old.request"), emptySet()).isEmpty())
    }

    @Test fun sharedUidAliasesMustMigrateTogether() {
        val aliases = setOf("first", "second")
        assertTrue(FirewallScopePolicy.isIsolated(aliases, aliases, aliases))
        assertFalse(FirewallScopePolicy.isIsolated(aliases, setOf("first"), aliases))
        assertFalse(FirewallScopePolicy.isIsolated(emptySet(), aliases, aliases))
    }
}
