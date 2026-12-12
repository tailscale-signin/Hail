package com.aistra.hail.firewall.utils

import android.content.SharedPreferences
import com.aistra.hail.firewall.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test

class ManualFirewallStateTest {
    @Test fun confirmedAbsentUnownedTargetIsRetiredWithoutClaimingProtectionOrLosingSelection() {
        val prefs = MemoryPreferences()
        prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("com.live.app", "com.removed.app")).commit()
        ManualFirewallState.recordRequest(prefs, setOf("com.live.app", "com.removed.app"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("com.live.app", "com.removed.app"), emptySet(), setOf("com.live.app"), emptySet())
        ManualFirewallState.recordRetryability(prefs, mapOf("com.removed.app" to "[PACKAGE_NOT_INSTALLED]"))
        ManualFirewallState.retireAbsentRequests(prefs, setOf("com.removed.app"))
        assertEquals(setOf("com.live.app"), ManualFirewallState.requestedKeys(prefs))
        assertEquals(setOf("com.live.app"), ManualFirewallState.verifiedKeys(prefs))
        assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
        assertEquals(0, ManualFirewallState.pendingDiagnostics(prefs).outstandingFailures)
        assertEquals(setOf("com.live.app", "com.removed.app"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, null))
    }

    @Test fun transientLookupFailureRetainsTargetAndGetsOnlyTheExistingBoundedRetryPolicy() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("com.unavailable.app", "com.changed.app"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf("com.unavailable.app" to "[PACKAGE_STATE_UNAVAILABLE]",
            "com.changed.app" to "[UID_UNRESOLVED]"))
        assertEquals(setOf("com.unavailable.app"), ManualFirewallState.retryableKeys(prefs))
        assertEquals(setOf("com.unavailable.app", "com.changed.app"), ManualFirewallState.pendingBlocks(prefs))
        assertEquals(listOf(250L, 1000L, 3000L), FirewallRetryPolicy.delaysMs)
    }

    @Test fun absentLastRequestRemainsFailedAfterUnrelatedCleanupCompletes() {
        val prefs = MemoryPreferences()
        prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("absent")).commit()
        ManualFirewallState.recordRequest(prefs, setOf("absent"), setOf("cleanup"), intent = true)
        assertTrue(ManualFirewallActivationPolicy.allRequestedTargetsAbsent(true,
            ManualFirewallState.requestedKeys(prefs), setOf("absent")))
        ManualFirewallState.retireAbsentRequests(prefs, setOf("absent"))
        ManualFirewallState.recordRetryability(prefs, mapOf("_firewall" to "[NO_TARGETS]",
            "cleanup" to "[UID_RULE_CONFLICT]"))
        assertEquals(setOf("cleanup"), ManualFirewallState.pendingAllows(prefs))
        assertEquals(FirewallProtectionState.FAILED, ManualFirewallState.protection(prefs))

        ManualFirewallState.recordResults(prefs, emptySet(), setOf("cleanup"), emptySet(), setOf("cleanup"))
        ManualFirewallState.recordRetryability(prefs, emptyMap())
        assertTrue(ManualFirewallState.requestedKeys(prefs).isEmpty())
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        assertFalse(ManualFirewallState.hasPending(prefs))
        assertEquals(setOf("NO_TARGETS"), ManualFirewallState.pendingDiagnostics(prefs).outstandingCategories)
        assertEquals(FirewallProtectionState.FAILED, ManualFirewallState.protection(prefs))
        assertTrue(ManualFirewallState.intent(prefs))
        assertEquals(setOf("absent"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, null))
    }

    @Test fun newlyAddedTargetClearsNoTargetsOnlyAfterItsDenyIsVerified() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, emptySet(), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf("_firewall" to "[NO_TARGETS]"))
        ManualFirewallState.recordRequest(prefs, setOf("live"), emptySet())
        ManualFirewallState.recordRetryability(prefs, mapOf("live" to "[UID_READBACK_UNAVAILABLE]"))
        assertTrue("NO_TARGETS" in ManualFirewallState.pendingDiagnostics(prefs).outstandingCategories)
        assertEquals(FirewallProtectionState.FAILED, ManualFirewallState.protection(prefs))

        ManualFirewallState.recordResults(prefs, setOf("live"), emptySet(), setOf("live"), emptySet())
        ManualFirewallState.recordRetryability(prefs, emptyMap())
        assertEquals(setOf("live"), ManualFirewallState.requestedKeys(prefs))
        assertEquals(setOf("live"), ManualFirewallState.verifiedKeys(prefs))
        assertFalse(ManualFirewallState.hasPending(prefs))
        assertEquals(0, ManualFirewallState.pendingDiagnostics(prefs).outstandingFailures)
        assertEquals(FirewallProtectionState.PROTECTED, ManualFirewallState.protection(prefs))
    }

    @Test fun noTargetsRecoveryPreservesUnrelatedGlobalAndLegacyFailures() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("live"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf("_firewall" to "[NO_TARGETS]",
            "_watcher" to "[BACKEND_NOT_READY]"))
        prefs.edit().putInt(ManualFirewallState.KEY_FAILURE_COUNT, 3).commit() // One older unclassified failure.
        ManualFirewallState.recordResults(prefs, setOf("live"), emptySet(), setOf("live"), emptySet())
        ManualFirewallState.recordRetryability(prefs, emptyMap())
        val pending = ManualFirewallState.pendingDiagnostics(prefs)
        assertEquals(2, pending.outstandingFailures)
        assertEquals(setOf("BACKEND_NOT_READY", "UNCLASSIFIED"), pending.outstandingCategories)
        assertEquals(FirewallProtectionState.PARTIAL, ManualFirewallState.protection(prefs))
    }

    @Test fun verifiedTargetDoesNotEraseOtherFailureCategoriesAlongsideNoTargets() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("live"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf("_firewall" to "[NO_TARGETS] [OPERATION_EXCEPTION]"))
        ManualFirewallState.recordResults(prefs, setOf("live"), emptySet(), setOf("live"), emptySet())
        ManualFirewallState.recordRetryability(prefs, emptyMap())
        assertEquals(setOf("NO_TARGETS", "OPERATION_EXCEPTION"),
            ManualFirewallState.pendingDiagnostics(prefs).outstandingCategories)
        assertEquals(FirewallProtectionState.PARTIAL, ManualFirewallState.protection(prefs))
    }

    @Test fun partialCompletionPreservesSelectedAppsAndDurablePendingTargets() {
        val prefs = MemoryPreferences()
        prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("a", "b")).commit()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b"), emptySet(), setOf("a"), emptySet())
        ManualFirewallState.recordRetryability(prefs, mapOf("b" to "[UID_BATCH_READBACK]"))
        assertEquals(setOf("a", "b"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, mutableSetOf()))
        assertEquals(setOf("a", "b"), ManualFirewallState.requestedKeys(prefs))
        assertEquals(setOf("a"), ManualFirewallState.verifiedKeys(prefs))
        assertEquals(setOf("b"), ManualFirewallState.pendingBlocks(prefs))
        assertEquals(setOf("b"), ManualFirewallState.retryableKeys(prefs))
        assertEquals(FirewallProtectionState.PARTIAL, ManualFirewallState.protection(prefs))
    }

    @Test fun scopeAndInvalidationBecomeVisibleInOneCommit() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b"), emptySet(), setOf("a", "b"), emptySet())
        prefs.committed.clear()
        ManualFirewallState.recordScopeRequest(prefs, "a", MainActivity.KEY_MOBILE_ONLY_APPS, setOf("a"))
        assertEquals(1, prefs.committed.size)
        val transaction = prefs.committed.single()
        assertEquals(setOf("a"), transaction[MainActivity.KEY_MOBILE_ONLY_APPS])
        assertEquals(setOf("a"), transaction[ManualFirewallState.KEY_PENDING_SCOPES])
        assertEquals(setOf("a"), transaction[ManualFirewallState.KEY_PENDING_BLOCKS])
        assertEquals(setOf("b"), transaction[ManualFirewallState.KEY_VERIFIED])
        assertEquals(setOf("a", "b"), transaction[ManualFirewallState.KEY_REQUESTED])
    }

    @Test fun invalidationKeepsOnlyPreviouslyAuthorizedTransientRetry() {
        val prefs = MemoryPreferences()
        val targets = setOf("transient", "permanent", "verified")
        ManualFirewallState.recordRequest(prefs, targets, emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, targets, emptySet(), setOf("verified"), emptySet())
        ManualFirewallState.recordRetryability(prefs, mapOf(
            "transient" to "[UID_READBACK_UNAVAILABLE]", "permanent" to "[UID_RULE_CONFLICT]"))
        ManualFirewallState.invalidateVerification(prefs, targets + "unrelated")
        assertEquals(setOf("transient"), ManualFirewallState.retryableKeys(prefs))
        assertEquals(targets, ManualFirewallState.pendingBlocks(prefs))
    }

    @Test fun helperUpgradeRearmsOnlyOutstandingAuthorizedDebt() {
        val prefs = MemoryPreferences()
        val targets = setOf("upgrade", "conflict", "transient")
        ManualFirewallState.recordRequest(prefs, targets, emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf(
            "upgrade" to "[SHIZUKU_HELPER_UPGRADE_REQUIRED] [UID_READBACK_UNAVAILABLE]",
            "conflict" to "[SHIZUKU_HELPER_UPGRADE_REQUIRED] [UID_RULE_CONFLICT]",
            "transient" to "[UID_READBACK_UNAVAILABLE]"))
        assertTrue(ManualFirewallState.hasHelperUpgradeDebt(prefs))
        ManualFirewallState.rearmHelperUpgradeRetries(prefs)
        assertEquals(setOf("upgrade", "transient"), ManualFirewallState.retryableKeys(prefs))
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        ManualFirewallState.recordRequest(prefs, emptySet(), targets, intent = false, replace = true)
        // Stopping policy cannot rearm a deny, but pending authorized cleanup remains eligible.
        assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
    }

    @Test fun permanentFailureDoesNotReceiveAutomaticRetries() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("transient", "conflict"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf(
            "transient" to "[UID_READBACK_UNAVAILABLE]", "conflict" to "[UID_RULE_CONFLICT]"))
        assertEquals(setOf("transient"), ManualFirewallState.retryableKeys(prefs))
        assertEquals(setOf("transient", "conflict"), ManualFirewallState.pendingBlocks(prefs))
    }

    @Test fun batchScopePersistsEveryChoiceAndInvalidatesOnlyAffectedEvidenceAtomically() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b", "c"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b", "c"), emptySet(), setOf("a", "b", "c"), emptySet())
        prefs.edit().putStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, setOf("untouched")).commit()
        prefs.committed.clear()
        ManualFirewallState.recordScopeRequests(prefs, setOf("a", "b", "10:a"), MainActivity.KEY_MOBILE_ONLY_APPS, setOf("a", "b"))
        assertEquals(1, prefs.committed.size)
        assertEquals(setOf("untouched", "a", "b", "10:a"), prefs.getStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, null))
        assertEquals(setOf("a", "b"), ManualFirewallState.pendingScopes(prefs))
        assertEquals(setOf("c"), ManualFirewallState.verifiedKeys(prefs))
        ManualFirewallState.recordScopeRequests(prefs, setOf("a", "10:a"), null, setOf("a"))
        assertEquals(setOf("untouched", "b"), prefs.getStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, null))
    }

    @Test fun unsupportedGranularScopeCannotRewriteAnExistingMeteredChoice() {
        val prefs = MemoryPreferences()
        prefs.edit().putStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, setOf("a")).commit()
        prefs.committed.clear()
        assertThrows(IllegalArgumentException::class.java) {
            ManualFirewallState.recordScopeRequests(prefs, setOf("a"), "local", setOf("a"))
        }
        assertTrue(prefs.committed.isEmpty())
        assertEquals(setOf("a"), prefs.getStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, null))
    }

    @Test fun stopIntentCancelsDeniesWhileKeepingOutstandingCleanup() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b"), emptySet(), setOf("a"), emptySet())
        ManualFirewallState.recordRequest(prefs, emptySet(), setOf("a", "b"), intent = false, replace = true)
        assertFalse(ManualFirewallState.intent(prefs))
        assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        assertEquals(setOf("a", "b"), ManualFirewallState.pendingAllows(prefs))
        assertEquals(FirewallProtectionState.FAILED, ManualFirewallState.protection(prefs))
    }

    @Test fun legacyActivePackagesAreNotManualVerificationEvidence() {
        val prefs = MemoryPreferences()
        prefs.edit().putBoolean(MainActivity.KEY_FIREWALL_ENABLED, true)
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, setOf("possibly.automatic")).commit()
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        assertEquals(FirewallProtectionState.RECOVERING, ManualFirewallState.protection(prefs))
    }

    @Test fun dynamicFocusDenyPopulatesTheManualLedgerAfterAnEmptyEnable() {
        val prefs = MemoryPreferences()
        prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("a", "b")).commit()
        ManualFirewallState.recordRequest(prefs, emptySet(), emptySet(), intent = true)
        ManualFirewallState.recordDynamicRequest(prefs, setOf("a", "b"), emptySet())
        ManualFirewallState.recordDynamicResults(prefs, setOf("a", "b"), emptySet(), setOf("a"), emptySet(),
            mapOf("b" to "[UID_CHAIN_READBACK]"))
        assertEquals(setOf("a", "b"), ManualFirewallState.requestedKeys(prefs))
        assertEquals(setOf("a"), ManualFirewallState.verifiedKeys(prefs))
        assertEquals(setOf("b"), ManualFirewallState.pendingBlocks(prefs))
        assertEquals(setOf("b"), ManualFirewallState.retryableKeys(prefs))
        assertTrue(ManualFirewallState.intent(prefs))
        assertEquals(setOf("a", "b"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, mutableSetOf()))
    }

    @Test fun failedDynamicRestorationDoesNotRetainOldVerifiedEvidence() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a"), emptySet(), setOf("a"), emptySet())
        ManualFirewallState.recordDynamicRequest(prefs, setOf("a"), emptySet())
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        ManualFirewallState.recordDynamicResults(prefs, setOf("a"), emptySet(), emptySet(), emptySet(),
            mapOf("a" to "[UID_RULE_CONFLICT]"))
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        assertEquals(setOf("a"), ManualFirewallState.pendingBlocks(prefs))
        assertTrue(ManualFirewallState.retryableKeys(prefs).isEmpty())
    }

    @Test fun liveInvalidationPreservesIntentAndDoesNotAuthorizeForeignRuleRetries() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b"), emptySet(), setOf("a", "b"), emptySet())
        ManualFirewallState.invalidateVerification(prefs, setOf("a", "not.claimed"))
        assertEquals(setOf("a", "b"), ManualFirewallState.requestedKeys(prefs))
        assertEquals(setOf("b"), ManualFirewallState.verifiedKeys(prefs))
        assertEquals(setOf("a"), ManualFirewallState.pendingBlocks(prefs))
        assertTrue(ManualFirewallState.retryableKeys(prefs).isEmpty())
        assertTrue(ManualFirewallState.intent(prefs))
    }

    @Test fun dynamicRestorationCannotSkipAnUnfinishedScopeMigration() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordScopeRequest(prefs, "a", MainActivity.KEY_MOBILE_ONLY_APPS, setOf("a"))
        assertThrows(IllegalStateException::class.java) {
            ManualFirewallState.recordDynamicRequest(prefs, setOf("a"), emptySet())
        }
        assertEquals(setOf("a"), ManualFirewallState.pendingScopes(prefs))
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
    }

    @Test fun successfulDynamicRecoveryClearsItsKnownFailureCount() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf("a" to "[UID_BATCH_READBACK]"))
        ManualFirewallState.recordDynamicRequest(prefs, setOf("a"), emptySet())
        ManualFirewallState.recordDynamicResults(prefs, setOf("a"), emptySet(), setOf("a"), emptySet(), emptyMap())
        assertEquals(0, prefs.getInt(ManualFirewallState.KEY_FAILURE_COUNT, -1))
        assertFalse(ManualFirewallState.hasPending(prefs))
        assertEquals(FirewallProtectionState.PROTECTED, ManualFirewallState.protection(prefs))
    }

    @Test fun dynamicRecoveryPreservesOtherTargetsGlobalFailuresAndUnknownLegacyCount() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf("a" to "[UID_BATCH_READBACK]",
            "b" to "[UID_BATCH_READBACK]", "_watcher" to "[BACKEND_NOT_READY]"))
        ManualFirewallState.recordDynamicResults(prefs, setOf("a"), emptySet(), setOf("a"), emptySet(), emptyMap())
        assertEquals(2, prefs.getInt(ManualFirewallState.KEY_FAILURE_COUNT, -1))
        ManualFirewallState.recordDynamicResults(prefs, setOf("b"), emptySet(), setOf("b"), emptySet(), emptyMap())
        assertEquals(1, prefs.getInt(ManualFirewallState.KEY_FAILURE_COUNT, -1))
        assertEquals(FirewallProtectionState.PARTIAL, ManualFirewallState.protection(prefs))

        val legacy = MemoryPreferences()
        ManualFirewallState.recordRequest(legacy, setOf("a"), emptySet(), intent = true)
        legacy.edit().putInt(ManualFirewallState.KEY_FAILURE_COUNT, 2).commit()
        ManualFirewallState.recordDynamicResults(legacy, setOf("a"), emptySet(), setOf("a"), emptySet(), emptyMap())
        assertEquals(2, legacy.getInt(ManualFirewallState.KEY_FAILURE_COUNT, -1))
        assertEquals(FirewallProtectionState.PARTIAL, ManualFirewallState.protection(legacy))
        ManualFirewallState.recordRetryability(legacy, emptyMap())
        assertEquals(FirewallProtectionState.PARTIAL, ManualFirewallState.protection(legacy))
        ManualFirewallState.recordRetryability(legacy, emptyMap(), fullyResolved = true)
        assertEquals(FirewallProtectionState.PROTECTED, ManualFirewallState.protection(legacy))
    }

    @Test fun freshAutomaticObservationCompletesOnlyExactEligibleManualClaims() {
        val prefs = MemoryPreferences()
        prefs.edit().putInt(ManualFirewallState.KEY_BOOT, 5).commit()
        val requested = setOf("fresh", "unobserved.alias", "scope", "allow")
        ManualFirewallState.recordRequest(prefs, requested, emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, requested, emptySet(), requested, emptySet())
        ManualFirewallState.invalidateVerification(prefs, requested)
        ManualFirewallState.recordScopeRequest(prefs, "scope", MainActivity.KEY_MOBILE_ONLY_APPS, setOf("scope"))
        ManualFirewallState.recordRequest(prefs, emptySet(), setOf("allow"))
        ManualFirewallState.recordRetryability(prefs, mapOf("fresh" to "[UID_BATCH_READBACK]",
            "unobserved.alias" to "[UID_READBACK_UNAVAILABLE]", "_watcher" to "[BACKEND_NOT_READY]"))
        ManualFirewallState.requestChain(prefs, true)
        ManualFirewallState.recordFreshVerification(prefs, 5, setOf("fresh", "scope", "allow", "automatic.only"))
        assertEquals(setOf("fresh"), ManualFirewallState.verifiedKeys(prefs))
        assertEquals(setOf("unobserved.alias", "scope"), ManualFirewallState.pendingBlocks(prefs))
        assertEquals(setOf("allow"), ManualFirewallState.pendingAllows(prefs))
        assertEquals(setOf("scope"), ManualFirewallState.pendingScopes(prefs))
        assertEquals(requested - "allow", ManualFirewallState.requestedKeys(prefs))
        assertEquals("ENABLE", ManualFirewallState.pendingChain(prefs))
        assertEquals(2, prefs.getInt(ManualFirewallState.KEY_FAILURE_COUNT, -1))
    }

    @Test fun freshObservationRequiresLiveIntentAndMatchingKnownBootAndPreservesLegacyFailures() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a"), emptySet(), intent = true)
        prefs.edit().putInt(ManualFirewallState.KEY_FAILURE_COUNT, 1).commit()
        ManualFirewallState.recordFreshVerification(prefs, -1, setOf("a"))
        ManualFirewallState.recordFreshVerification(prefs, 5, setOf("a"))
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        prefs.edit().putInt(ManualFirewallState.KEY_BOOT, 4).commit()
        ManualFirewallState.recordFreshVerification(prefs, 5, setOf("a"))
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        prefs.edit().putInt(ManualFirewallState.KEY_BOOT, 5).commit()
        ManualFirewallState.recordIntent(prefs, false)
        ManualFirewallState.recordFreshVerification(prefs, 5, setOf("a"))
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        ManualFirewallState.recordIntent(prefs, true)
        ManualFirewallState.recordFreshVerification(prefs, 5, setOf("a"))
        assertEquals(setOf("a"), ManualFirewallState.verifiedKeys(prefs))
        assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
        assertEquals(1, prefs.getInt(ManualFirewallState.KEY_FAILURE_COUNT, -1))
    }

    @Test fun scopedSuccessPreservesTheOtherPendingTargetsFailureReason() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf("a" to "[UID_READBACK_UNAVAILABLE]",
            "b" to "[UID_RULE_CONFLICT] private payload"))
        ManualFirewallState.recordRequest(prefs, setOf("a"), emptySet())
        ManualFirewallState.recordResults(prefs, setOf("a"), emptySet(), setOf("a"), emptySet())
        ManualFirewallState.recordRetryability(prefs, emptyMap())
        assertEquals(setOf("b"), ManualFirewallState.pendingBlocks(prefs))
        assertEquals(1, prefs.getInt(ManualFirewallState.KEY_FAILURE_COUNT, -1))
        val evidence = ManualFirewallState.pendingDiagnostics(prefs)
        assertEquals(setOf("UID_RULE_CONFLICT"), evidence.pendingCategories)
        assertEquals(0, evidence.unclassifiedTargets)
        assertEquals(0, evidence.retryableTargets)
        assertFalse(prefs.all.values.toString().contains("private payload"))
    }

    @Test fun scopedBackendFailureCannotGrantRetriesToAnotherPermanentFailure() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("conflict"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf("conflict" to "[UID_RULE_CONFLICT]"))
        ManualFirewallState.recordRequest(prefs, setOf("new.request"), emptySet())
        ManualFirewallState.recordRetryability(prefs, mapOf("_backend" to "[BACKEND_NOT_READY]"))
        assertEquals(setOf("new.request"), ManualFirewallState.retryableKeys(prefs))
        assertEquals(setOf("BACKEND_NOT_READY", "UID_RULE_CONFLICT"), ManualFirewallState.pendingDiagnostics(prefs).pendingCategories)
        ManualFirewallState.recordBackendReady(prefs)
        ManualFirewallState.recordResults(prefs, setOf("new.request"), emptySet(), setOf("new.request"), emptySet())
        ManualFirewallState.recordRetryability(prefs, emptyMap())
        assertEquals(setOf("UID_RULE_CONFLICT"), ManualFirewallState.pendingDiagnostics(prefs).outstandingCategories)
    }

    @Test fun stopIntentAndManualCleanupAreDurableInTheSameTransaction() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b"), emptySet(), setOf("a"), emptySet())
        prefs.edit().putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, setOf("a", "automatic.only")).commit()
        prefs.committed.clear()
        assertEquals(false, ManualFirewallState.prepareToggle(prefs, requested = null))
        val transaction = prefs.committed.single()
        assertEquals(false, transaction[ManualFirewallState.KEY_INTENT])
        assertEquals(emptySet<String>(), transaction[ManualFirewallState.KEY_REQUESTED])
        assertEquals(emptySet<String>(), transaction[ManualFirewallState.KEY_PENDING_BLOCKS])
        assertEquals(setOf("a", "b"), transaction[ManualFirewallState.KEY_PENDING_ALLOWS])
        assertEquals("DISABLE", transaction[ManualFirewallState.KEY_PENDING_CHAIN])
        assertEquals(setOf("a", "automatic.only"), transaction[MainActivity.KEY_ACTIVE_PACKAGES])
    }

    @Test fun toggleUsesCanonicalIntentAndDoesNotTrustTheRawEnabledFlag() {
        val prefs = MemoryPreferences()
        prefs.edit().putBoolean(MainActivity.KEY_FIREWALL_ENABLED, false).commit()
        ManualFirewallState.recordIntent(prefs, true)
        assertEquals(false, ManualFirewallState.prepareToggle(prefs, requested = null))
        prefs.edit().putBoolean(MainActivity.KEY_FIREWALL_ENABLED, true).commit()
        assertEquals(true, ManualFirewallState.prepareToggle(prefs, requested = null))
        assertTrue(ManualFirewallState.intent(prefs))
    }

    @Test fun delayedAutomationCannotPrepareAnEnableAfterExplicitStop() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordIntent(prefs, false)
        prefs.committed.clear()
        assertNull(ManualFirewallState.prepareToggle(prefs, requested = true, onlyIfRequested = true))
        assertFalse(ManualFirewallState.intent(prefs))
        assertTrue(prefs.committed.isEmpty())
    }

    @Test fun pendingWithoutSavedCausesIsExportedAsUnclassified() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, (1..19).map { "private.app$it" }.toSet(), emptySet(), intent = true)
        val evidence = ManualFirewallState.pendingDiagnostics(prefs)
        assertEquals(19, evidence.unclassifiedTargets)
        assertEquals(0, evidence.retryableTargets)
        assertEquals(setOf("UNCLASSIFIED"), evidence.pendingCategories)
        assertFalse(evidence.pendingCategories.contains("READBACK_FAILED"))
        assertEquals(0, evidence.outstandingFailures)
    }

    @Test fun diagnosticTextAndAgeMetadataAreSavedTogether() {
        val prefs = MemoryPreferences()
        val receipt = FirewallOperationReceipt(FirewallOperationKind.DELTA, "SHIZUKU", true,
            emptyMap(), true, true, true, false, false)
        ManualFirewallState.recordDiagnostic(prefs, receipt, boot = 12, now = 1_000)
        val transaction = prefs.committed.single()
        assertEquals(12, transaction[ManualFirewallState.KEY_LAST_REPORT_BOOT])
        assertEquals(1_000L, transaction[ManualFirewallState.KEY_LAST_REPORT_ELAPSED])
        assertTrue((transaction[ManualFirewallState.KEY_LAST_REPORT] as String).startsWith("Hail firewall diagnostic v2"))
        assertEquals(FirewallDiagnosticHistory(true, 250), ManualFirewallState.diagnosticHistory(prefs, 12, 1_250))
        assertEquals(FirewallDiagnosticHistory(false, null), ManualFirewallState.diagnosticHistory(prefs, 13, 1_250))
    }

    internal class MemoryPreferences : SharedPreferences {
        private val values = linkedMapOf<String, Any?>()
        val committed = mutableListOf<Map<String, Any?>>()
        var failNextCommits = 0
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val writes = linkedMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clear = false
            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { writes[key] = value }
            override fun putStringSet(key: String, value: MutableSet<String>?): SharedPreferences.Editor = apply { writes[key] = value?.toSet() }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { writes[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { writes[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { writes[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { writes[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { removed.add(key) }
            override fun clear(): SharedPreferences.Editor = apply { clear = true }
            override fun commit(): Boolean {
                if (clear) values.clear()
                removed.forEach(values::remove)
                values.putAll(writes)
                committed.add(values.toMap())
                if (failNextCommits > 0) {
                    failNextCommits--
                    return false
                }
                return true
            }
            override fun apply() { commit() }
        }
    }
}
