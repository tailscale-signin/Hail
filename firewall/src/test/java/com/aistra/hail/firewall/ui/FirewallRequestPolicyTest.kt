package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.ui.FirewallRequestPolicy.Permission
import org.junit.Assert.*
import org.junit.Test

class FirewallRequestPolicyTest {
    @Test fun confirmationRespectsUserPreferenceWithoutOverwritingItForOtherModes() {
        for (mode in FirewallMode.entries) {
            assertEquals(mode == FirewallMode.DEFAULT, FirewallRequestPolicy.needsConfirmation(mode, false))
            assertFalse(FirewallRequestPolicy.needsConfirmation(mode, true))
        }
    }

    @Test fun confirmationRejectsReinstalledHiddenOrChangedSelection() {
        val reviewed = mapOf("sample.app" to 10001)
        fun valid(rows: Map<String, Int> = reviewed, selection: Set<String> = reviewed.keys,
                  resumed: Boolean = true, busy: Boolean = false, enabled: Boolean = false) =
            FirewallRequestPolicy.canEnable(reviewed, rows, selection, resumed, busy, enabled)
        assertTrue(valid())
        assertFalse(valid(rows = mapOf("sample.app" to 10002)))
        assertFalse(valid(selection = reviewed.keys + "hidden.app"))
        assertFalse(valid(selection = emptySet()))
        assertFalse(valid(resumed = false))
        assertFalse(valid(busy = true))
        assertFalse(valid(enabled = true))
        assertFalse(FirewallRequestPolicy.canEnable(emptyMap(), emptyMap(), emptySet(), true, false, false))
    }

    @Test fun permissionChainCommitsOnlyWhenTheRequestedCapabilityIsAvailable() {
        assertEquals(Permission.OVERLAY, FirewallRequestPolicy.next(true, false, false))
        assertEquals(Permission.OVERLAY, FirewallRequestPolicy.next(true, false, true))
        assertEquals(Permission.NOTIFICATIONS, FirewallRequestPolicy.next(true, true, false))
        assertEquals(Permission.NOTIFICATIONS, FirewallRequestPolicy.next(false, false, false))
        assertEquals(Permission.APPLY, FirewallRequestPolicy.next(true, true, true))
        assertEquals(Permission.APPLY, FirewallRequestPolicy.next(false, false, true))
    }
}
