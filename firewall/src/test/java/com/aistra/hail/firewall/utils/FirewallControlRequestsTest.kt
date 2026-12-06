package com.aistra.hail.firewall.utils

import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.model.Profile
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray

class FirewallControlRequestsTest {
    private fun preferences() = ManualFirewallStateTest.MemoryPreferences()
    private val tile = FirewallControlTrace.Source.QUICK_SETTINGS
    private fun profile(packages: Set<String> = setOf("profile.app")) = Profile("profile-id", "Profile fixture",
        packages, "ADAPTIVE", "{}", false, 123L, "shield", 2)

    @Test fun profileSelectionIsCapturedAtAdmissionBeforeAnyQueuedWork() {
        val prefs = preferences()
        val packages = mutableSetOf("accepted.app")
        val accepted = profile(packages)
        val command = FirewallControlRequests.admit(prefs, true, 5, 100, tile, accepted)
        packages.add("edited.later")
        assertTrue(ManualFirewallState.intent(prefs))
        assertTrue(FirewallControlRequests.hasPendingProfile(prefs))
        assertEquals(accepted.id, command.profileId)
        assertEquals(profile(setOf("accepted.app")), FirewallControlRequests.profile(requireNotNull(
            FirewallControlRequests.pending(prefs))))
        assertFalse(prefs.contains(MainActivity.KEY_SELECTED_APPS))
        assertEquals(command, FirewallControlRequests.pending(prefs))
    }

    @Test fun laterOffSupersedesProfileOnWithoutAnyDelayedReadmission() {
        val prefs = preferences()
        val selected = profile()
        val on = FirewallControlRequests.admit(prefs, true, 5, 100, tile, selected)
        val off = FirewallControlRequests.admit(prefs, false, 5, 101, FirewallControlTrace.Source.NOTIFICATION)
        assertFalse(ManualFirewallState.intent(prefs))
        assertFalse(FirewallControlRequests.hasPendingProfile(prefs))
        assertNull(FirewallControlRequests.profile(requireNotNull(FirewallControlRequests.pending(prefs))))
        assertFalse(prefs.contains("manual_firewall_control_profile_id_v1"))
        assertFalse(prefs.contains("manual_firewall_control_profile_json_v1"))
        // Older queued work retains its own immutable selection, but cannot erase the later Off.
        assertEquals(selected, FirewallControlRequests.profile(on))
        ManualFirewallState.recordIntent(prefs, true)
        assertFalse(FirewallControlRequests.complete(prefs, on))
        assertEquals(off, FirewallControlRequests.pending(prefs))
        assertFalse(ManualFirewallState.intent(prefs))
        assertTrue(FirewallControlRequests.complete(prefs, off))
        assertFalse(ManualFirewallState.intent(prefs))
    }

    @Test fun processRecoveryKeepsAcceptedProfileEvenIfTheStoredProfileWasDeleted() {
        val prefs = preferences()
        val selected = profile()
        val command = FirewallControlRequests.admit(prefs, true, 5, 100, tile, selected)
        prefs.edit().putString(MainActivity.KEY_PROFILES, "[]").commit()
        FirewallControlRequests.prepareForBoot(prefs, 5, autoStart = false)
        val recovered = requireNotNull(FirewallControlRequests.pending(prefs))
        assertEquals(command, recovered)
        assertEquals(selected, FirewallControlRequests.profile(recovered))
        assertTrue(FirewallControlRequests.complete(prefs, recovered))
        assertFalse(prefs.contains("manual_firewall_control_profile_id_v1"))
        assertFalse(prefs.contains("manual_firewall_control_profile_json_v1"))
    }

    @Test fun rebootKeepsUnappliedProfileOnlyWhenAutomaticStartAllowsIt() {
        for (autoStart in listOf(false, true)) {
            val prefs = preferences()
            ManualFirewallState.recordIntent(prefs, false)
            val selected = profile()
            val command = FirewallControlRequests.admit(prefs, true, 5, 100, tile, selected)
            FirewallControlRequests.prepareForBoot(prefs, 6, autoStart)
            val recovered = FirewallControlRequests.pending(prefs)
            if (autoStart) {
                assertEquals(command.copy(boot = 6), recovered)
                assertEquals(selected, FirewallControlRequests.profile(requireNotNull(recovered)))
                assertTrue(ManualFirewallState.intent(prefs))
                // Base intent must not enable the old selection if a corrupt payload is rejected.
                assertFalse(prefs.getBoolean(ManualFirewallState.KEY_INTENT, true))
            } else {
                assertNull(recovered)
                assertFalse(ManualFirewallState.intent(prefs))
                assertFalse(prefs.contains("manual_firewall_control_profile_json_v1"))
            }
        }
    }

    @Test fun migrationCannotTurnProfileAdmissionIntoIntentForThePreviousSelection() {
        for (previousIntent in listOf(false, true)) {
            val prefs = preferences()
            ManualFirewallState.recordIntent(prefs, previousIntent)
            prefs.edit().putBoolean(MainActivity.KEY_FIREWALL_ENABLED, true).commit()
            FirewallControlRequests.admit(prefs, true, 5, 100, tile, profile())
            assertTrue(ManualFirewallState.intent(prefs))
            assertEquals(previousIntent, ManualFirewallState.existingSelectionIntent(prefs))
            FirewallControlRequests.prepareForBoot(prefs, 6, autoStart = true)
            assertEquals(previousIntent, ManualFirewallState.existingSelectionIntent(prefs))
            prefs.edit().putString("manual_firewall_control_profile_json_v1", "{}").commit()
            assertTrue(FirewallControlRequests.rejectProfile(prefs, requireNotNull(FirewallControlRequests.pending(prefs))))
            assertEquals(previousIntent, ManualFirewallState.intent(prefs))
        }
        val ordinary = preferences()
        ManualFirewallState.recordIntent(ordinary, false)
        FirewallControlRequests.admit(ordinary, true, 5, 100, tile)
        assertTrue("A generic On does authorize the existing selection", ManualFirewallState.existingSelectionIntent(ordinary))
        FirewallControlRequests.admit(ordinary, true, 5, 101, tile, profile())
        FirewallControlRequests.admit(ordinary, false, 5, 102, tile)
        assertFalse("A newer Off cancels every previous activation", ManualFirewallState.existingSelectionIntent(ordinary))
    }

    @Test fun failedAdmissionRestoresThePriorProfilePayloadAlongsideItsIntent() {
        val prefs = preferences()
        val selected = profile()
        val command = FirewallControlRequests.admit(prefs, true, 5, 100, tile, selected)
        prefs.failNextCommits = 2
        assertThrows(IllegalStateException::class.java) {
            FirewallControlRequests.admit(prefs, false, 5, 101, tile)
        }
        assertEquals(command, FirewallControlRequests.pending(prefs))
        assertEquals(selected, FirewallControlRequests.profile(requireNotNull(FirewallControlRequests.pending(prefs))))
    }

    @Test fun malformedProfileNeverFallsBackToEnablingThePreviousSelection() {
        for (previousIntent in listOf(false, true)) {
            val prefs = preferences()
            ManualFirewallState.recordIntent(prefs, previousIntent)
            prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("previous.app"))
                .putStringSet(ManualFirewallState.KEY_PENDING_ALLOWS, setOf("cleanup.app")).commit()
            FirewallControlRequests.admit(prefs, true, 5, 100, tile, profile())
            prefs.edit().putString("manual_firewall_control_profile_json_v1", "{}").commit()
            val malformed = requireNotNull(FirewallControlRequests.pending(prefs))
            assertThrows(Exception::class.java) { FirewallControlRequests.profile(malformed) }
            assertTrue(FirewallControlRequests.rejectProfile(prefs, malformed))
            assertNull(FirewallControlRequests.pending(prefs))
            assertEquals(previousIntent, ManualFirewallState.intent(prefs))
            assertEquals(setOf("previous.app"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, null))
            assertEquals(setOf("cleanup.app"), ManualFirewallState.pendingAllows(prefs))
        }
    }

    @Test fun malformedOlderProfileCannotRemoveANewerOff() {
        val prefs = preferences()
        val older = FirewallControlRequests.admit(prefs, true, 5, 100, tile, profile())
        val off = FirewallControlRequests.admit(prefs, false, 5, 101, tile)
        assertFalse(FirewallControlRequests.rejectProfile(prefs, older.copy(profileJson = "{}")))
        assertEquals(off, FirewallControlRequests.pending(prefs))
        assertFalse(ManualFirewallState.intent(prefs))
    }

    @Test fun profileRecoveryRejectsCoercedFieldAndPackageTypes() {
        val prefs = preferences()
        val selected = profile()
        val command = FirewallControlRequests.admit(prefs, true, 5, 100, tile, selected)
        val malformed = listOf(
            selected.toJson().put("name", 123),
            selected.toJson().put("mode", 123),
            selected.toJson().put("appModes", 123),
            selected.toJson().put("showSystem", "true"),
            selected.toJson().put("createdAt", "123"),
            selected.toJson().put("packages", JSONArray().put(123)),
            selected.toJson().put("id", "different-profile")
        )
        for (json in malformed) {
            assertThrows(IllegalArgumentException::class.java) {
                FirewallControlRequests.profile(command.copy(profileJson = json.toString()))
            }
        }
        assertEquals(command, FirewallControlRequests.pending(prefs))
    }

    @Test fun profilePayloadCannotBeAttachedToAnOffOrInvertedRequest() {
        val prefs = preferences()
        for (requested in listOf(false, null)) {
            assertThrows(IllegalArgumentException::class.java) {
                FirewallControlRequests.admit(prefs, requested, 5, 100, tile, profile())
            }
        }
        assertNull(FirewallControlRequests.pending(prefs))
    }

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
