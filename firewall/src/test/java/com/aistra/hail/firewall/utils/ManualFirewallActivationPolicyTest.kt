package com.aistra.hail.firewall.utils

import com.aistra.hail.firewall.FirewallMode
import org.junit.Assert.*
import org.junit.Test

class ManualFirewallActivationPolicyTest {
    @Test fun noModeMayEnableAnAttemptedSelectionWithoutOneVerifiedRequestedTarget() {
        for (mode in FirewallMode.entries) {
            assertFalse(mode.name, ManualFirewallActivationPolicy.shouldEnable(mode, setOf("absent"), emptySet()))
            assertFalse(mode.name, ManualFirewallActivationPolicy.shouldEnable(mode, setOf("absent"), setOf("automatic.only")))
            assertTrue(mode.name, ManualFirewallActivationPolicy.shouldEnable(mode, setOf("live", "pending"), setOf("live")))
        }
    }

    @Test fun intentionallyEmptyDynamicStartupRemainsValid() {
        for (mode in FirewallMode.entries) {
            assertEquals(mode.name, mode.allowsDynamicSelection(),
                ManualFirewallActivationPolicy.shouldEnable(mode, emptySet(), emptySet()))
        }
    }

    @Test fun onlyConfirmedRetirementOfTheLastRequestedDenyExhaustsProtection() {
        assertTrue(ManualFirewallActivationPolicy.allRequestedTargetsAbsent(true, setOf("absent"), setOf("absent")))
        assertFalse(ManualFirewallActivationPolicy.allRequestedTargetsAbsent(true, setOf("absent", "unavailable"), setOf("absent")))
        assertFalse(ManualFirewallActivationPolicy.allRequestedTargetsAbsent(true, setOf("live"), setOf("absent")))
        assertFalse(ManualFirewallActivationPolicy.allRequestedTargetsAbsent(true, setOf("unavailable"), emptySet()))
        // An allow-only cleanup or an intentionally empty policy has no requested deny to retire.
        assertFalse(ManualFirewallActivationPolicy.allRequestedTargetsAbsent(true, emptySet(), setOf("absent.allow")))
        assertFalse(ManualFirewallActivationPolicy.allRequestedTargetsAbsent(false, setOf("absent"), setOf("absent")))
    }
}
