package com.aistra.hail.app

import org.junit.Assert.*
import org.junit.Test

class FreezeCompatibilityRecoveryTest {
    @Test fun allSuspensionRefusedThenVerifiedDisableCountsEveryRecoveredAppExactlyOnce() {
        val names = (1..170).map { "app.$it" }.toSet()
        val initial = FreezeResult(emptySet(), setOf("already.frozen"), emptySet(), names,
            failureReasons = names.associateWith { "Suspension refused" })
        val disabled = FreezeResult(names, emptySet(), emptySet(), emptySet(), recoveryFallbacks = names)
        val result = FreezeCompatibilityRecovery.merge(initial, disabled)
        assertEquals(170, result.newlyFrozenCount)
        assertEquals(171, result.confirmedInstalledCount)
        assertEquals(names, result.recoveryFallbacks)
        assertTrue(result.failed.isEmpty())
        assertTrue(result.failureReasons.isEmpty())
    }

    @Test fun partialRecoveryRetainsEveryRealFailureAndItsSpecificReason() {
        val initial = FreezeResult(setOf("suspended"), emptySet(), emptySet(), setOf("recover", "protected", "gone"),
            failureReasons = mapOf("recover" to "refused", "protected" to "policy", "gone" to "refused"))
        val recovery = FreezeResult(setOf("recover"), emptySet(), emptySet(), setOf("protected"),
            notInstalled = setOf("gone"), failureReasons = mapOf("protected" to "Android policy prevents change"),
            recoveryFallbacks = setOf("recover"))
        val result = FreezeCompatibilityRecovery.merge(initial, recovery)
        assertEquals(setOf("suspended", "recover"), result.changed)
        assertEquals(setOf("protected"), result.failed)
        assertEquals(setOf("gone"), result.notInstalled)
        assertEquals(mapOf("protected" to "Android policy prevents change"), result.failureReasons)
        assertEquals(2, result.newlyFrozenCount)
    }

    @Test fun directSuspendThawPrivacyAndUncertainFailuresNeverChangeFreezeMethod() {
        assertTrue(FreezeCompatibilityRecovery.allowed(true, true, true, false, true))
        assertFalse(FreezeCompatibilityRecovery.allowed(false, true, true, false, true))
        assertFalse(FreezeCompatibilityRecovery.allowed(true, false, true, false, true))
        assertFalse(FreezeCompatibilityRecovery.allowed(true, true, false, false, true))
        assertFalse(FreezeCompatibilityRecovery.allowed(true, true, true, true, true))
        assertFalse(FreezeCompatibilityRecovery.allowed(true, true, true, false, false))
    }

    @Test fun disappearedFallbackTargetIsNotCountedAsBothMissingAndFailed() {
        val primary = FreezeResult(emptySet(), emptySet(), emptySet(), setOf("gone"),
            failureReasons = mapOf("gone" to "Suspension refused"))
        val recovery = FreezeResult(emptySet(), emptySet(), setOf("gone"), emptySet())
        val result = FreezeCompatibilityRecovery.merge(primary, recovery)
        assertEquals(setOf("gone"), result.missing)
        assertTrue(result.failed.isEmpty())
        assertTrue(result.failureReasons.isEmpty())
        assertEquals(0, result.newlyFrozenCount)
    }

    @Test fun bulkFreezeSkipsRetainedMetadataButExplicitPackageSettingsRemainAvailable() {
        assertTrue(FreezeCompatibilityRecovery.installedOnly(false, 294, false))
        assertFalse(FreezeCompatibilityRecovery.installedOnly(false, 1, false))
        assertTrue(FreezeCompatibilityRecovery.installedOnly(true, 1, false))
        assertFalse(FreezeCompatibilityRecovery.installedOnly(false, 4, true))
    }
}
