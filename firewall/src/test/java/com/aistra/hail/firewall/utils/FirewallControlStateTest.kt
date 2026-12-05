package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FirewallControlStateTest {
    private val state = FirewallControlState(false, false, FirewallProtectionState.DISABLED,
        0, 0, false, 0, false)

    @Test fun automaticProtectionNeverTurnsOnTheManualSwitch() {
        val automaticOnly = state.copy(automaticPresent = true, automaticVerified = 252)
        assertFalse(automaticOnly.manualIntent)
        assertEquals(FirewallControlState.Status.OFF, automaticOnly.status)
    }

    @Test fun failedActivationStillShowsTheEnabledIntentAndCleanupStillShowsOff() {
        val partial = state.copy(manualIntent = true, protection = FirewallProtectionState.PARTIAL, verified = 294, pending = 19)
        assertTrue(partial.manualIntent)
        assertEquals(FirewallControlState.Status.PARTIAL, partial.status)
        val stopped = partial.copy(manualIntent = false, protection = FirewallProtectionState.FAILED, verified = 0)
        assertFalse(stopped.manualIntent)
        assertEquals(FirewallControlState.Status.CLEANUP_PENDING, stopped.status)
        assertEquals(FirewallControlState.Status.CLEANUP_PENDING, state.copy(pendingChain = true).status)
    }

    @Test fun pendingWorkDoesNotPretendToBeVerifiedProtection() {
        assertEquals(FirewallControlState.Status.UPDATING, state.copy(busy = true).status)
        assertEquals(FirewallControlState.Status.RECOVERING,
            state.copy(manualIntent = true, protection = FirewallProtectionState.RECOVERING).status)
        assertEquals(FirewallControlState.Status.FAILED,
            state.copy(manualIntent = true, protection = FirewallProtectionState.FAILED).status)
    }
}
