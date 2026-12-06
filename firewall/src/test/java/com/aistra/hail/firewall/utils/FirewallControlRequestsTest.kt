package com.aistra.hail.firewall.utils

import com.aistra.hail.firewall.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test

class FirewallControlRequestsTest {
    private fun preferences() = ManualFirewallStateTest.MemoryPreferences()
    private val tile = FirewallControlTrace.Source.QUICK_SETTINGS

    @Test fun acceptedStopOverridesInFlightEnableWithoutErasingItsCleanupEvidence() {
        val prefs = preferences()
        ManualFirewallState.recordRequest(prefs, setOf("manual"), emptySet(), intent = true)
        prefs.edit().putBoolean(MainActivity.KEY_FIREWALL_ENABLED, true)
            .putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("manual"))
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, setOf("manual", "automatic")).commit()
        val command = FirewallControlRequests.admit(prefs, null, 5, 100, tile)
        assertFalse(command.enabled)
        assertFalse(ManualFirewallState.intent(prefs))
        // A slow older operation may still complete writes, but cannot reverse the accepted Off.
        ManualFirewallState.recordRequest(prefs, setOf("manual"), emptySet(), intent = true)
        assertFalse(ManualFirewallState.intent(prefs))
        assertEquals(setOf("manual"), ManualFirewallState.pendingBlocks(prefs))
        assertEquals(setOf("manual", "automatic"), prefs.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, null))
        assertEquals(setOf("manual"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, null))
        assertTrue(prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false))
    }

    @Test fun rapidTogglesResolveAtAdmissionAndOldCompletionCannotEraseTheLastTap() {
        val prefs = preferences()
        val on = FirewallControlRequests.admit(prefs, null, 5, 100, tile)
        val off = FirewallControlRequests.admit(prefs, null, 5, 100, tile)
        assertTrue(on.enabled)
        assertFalse(off.enabled)
        assertTrue(off.id > on.id)
        ManualFirewallState.recordIntent(prefs, true)
        assertFalse(FirewallControlRequests.complete(prefs, on))
        assertEquals(off, FirewallControlRequests.pending(prefs))
        assertFalse(ManualFirewallState.intent(prefs))
        assertTrue(FirewallControlRequests.complete(prefs, off))
        assertNull(FirewallControlRequests.pending(prefs))
        assertFalse(ManualFirewallState.intent(prefs))
    }

    @Test fun aProcessRestartReplaysAnExplicitTargetEvenIfTheFirstAttemptAlreadyAppliedIt() {
        val prefs = preferences()
        val on = FirewallControlRequests.admit(prefs, null, 5, 100, tile)
        ManualFirewallState.recordRequest(prefs, setOf("manual"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("manual"), emptySet(), setOf("manual"), emptySet())
        // Simulate process recreation: only the durable record remains, not an in-memory queue.
        FirewallControlRequests.prepareForBoot(prefs, 5, autoStart = false)
        val recovered = requireNotNull(FirewallControlRequests.pending(prefs))
        assertEquals(on, recovered)
        assertTrue(recovered.enabled)
        assertEquals(true, ManualFirewallState.prepareToggle(prefs, recovered.enabled))
        assertTrue(FirewallControlRequests.complete(prefs, recovered))
        assertTrue(ManualFirewallState.intent(prefs))
        assertNull(FirewallControlRequests.pending(prefs))
        assertFalse(FirewallControlRequests.complete(prefs, recovered))
    }

    @Test fun explicitSwitchAndToggleShareTheSameAcceptedIntent() {
        val prefs = preferences()
        val on = FirewallControlRequests.admit(prefs, true, 5, 100, source = null)
        assertFalse(on.toggle)
        val off = FirewallControlRequests.admit(prefs, null, 5, 101, tile)
        assertFalse(off.enabled)
        assertTrue(off.toggle)
        val explicitOff = FirewallControlRequests.admit(prefs, false, 5, 102, source = null)
        assertFalse(explicitOff.enabled)
        assertTrue(FirewallControlRequests.admit(prefs, null, 5, 103, tile).enabled)
    }

    @Test fun previousBootEnableRespectsAutomaticStartPreference() {
        for (autoStart in listOf(false, true)) {
            val prefs = preferences()
            FirewallControlRequests.admit(prefs, true, 5, 100, tile)
            FirewallControlRequests.prepareForBoot(prefs, 6, autoStart)
            assertNull(FirewallControlRequests.pending(prefs))
            assertEquals(autoStart, ManualFirewallState.intent(prefs))
        }
    }

    @Test fun previousBootStopStaysOffEvenWhenAutomaticStartIsAllowed() {
        val prefs = preferences()
        ManualFirewallState.recordIntent(prefs, true)
        FirewallControlRequests.admit(prefs, false, 5, 100, tile)
        FirewallControlRequests.prepareForBoot(prefs, 6, autoStart = true)
        assertNull(FirewallControlRequests.pending(prefs))
        assertFalse(ManualFirewallState.intent(prefs))
    }

    @Test fun explicitCurrentBootEnableDoesNotRequireAutomaticStartPermission() {
        val prefs = preferences()
        val on = FirewallControlRequests.admit(prefs, true, 6, 100, tile)
        FirewallControlRequests.prepareForBoot(prefs, 6, autoStart = false)
        assertEquals(on, FirewallControlRequests.pending(prefs))
        assertTrue(ManualFirewallState.intent(prefs))
    }

    @Test fun failedAdmissionRestoresOlderWorkEvenWhenCommitChangesMemoryBeforeFailing() {
        val prefs = preferences()
        val on = FirewallControlRequests.admit(prefs, true, 5, 100, tile)
        prefs.failNextCommits = 2 // Both the attempted write and rollback can fail on disk.
        assertThrows(IllegalStateException::class.java) {
            FirewallControlRequests.admit(prefs, false, 5, 101, tile)
        }
        assertEquals(on, FirewallControlRequests.pending(prefs))
        assertTrue(ManualFirewallState.intent(prefs))
        assertTrue(FirewallControlRequests.complete(prefs, on))
        assertNull(FirewallControlRequests.pending(prefs))
    }

    @Test fun failedFirstAdmissionDoesNotLeaveUnqueuedPendingWorkInMemory() {
        val prefs = preferences()
        prefs.failNextCommits = 1
        assertThrows(IllegalStateException::class.java) {
            FirewallControlRequests.admit(prefs, true, 5, 100, tile)
        }
        assertNull(FirewallControlRequests.pending(prefs))
        assertFalse(ManualFirewallState.intent(prefs))
    }
}
