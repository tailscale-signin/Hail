package com.aistra.hail.rog.power

import com.aistra.hail.rog.RogNativeMode
import org.junit.Assert.*
import org.junit.Test

class AsusSelectorPolicyTest {
    @Test fun retryIsBoundedAndExternalChangesRemainProtected() {
        val retry = AsusSelectorPolicy.ActivationRetry()
        assertFalse(retry.blocked(1, 0))
        retry.failed(1, 0)
        assertTrue(retry.blocked(1, 29_999))
        assertFalse(retry.blocked(1, 30_000))
        retry.failed(1, 30_000)
        assertTrue(retry.blocked(1, 90_000))
        assertFalse(retry.blocked(2, 90_000))
        retry.failed(2, 90_000, external = true)
        assertTrue(retry.blocked(2, 200_000))
        retry.reset()
        assertFalse(retry.blocked(2, 200_000))
    }

    @Test fun onlyFurtherAttemptsKeepTheFastRecheck() {
        val retry = AsusSelectorPolicy.ActivationRetry()
        assertFalse(retry.exhausted(1))
        retry.failed(1, 0)
        assertFalse(retry.exhausted(1))
        retry.failed(1, 30_000)
        assertTrue(retry.exhausted(1))
        assertFalse(retry.exhausted(2))
    }

    @Test fun oneChargerEventAllowsOneNewRequest() {
        val reversion = AsusSelectorPolicy.PowerSourceReversion(windowMs = 20_000L)
        assertFalse(reversion.available(0))
        reversion.changed(1_000)
        assertTrue(reversion.available(1_000))
        assertTrue(reversion.available(21_000))
        assertFalse(reversion.available(21_001))
        reversion.consume()
        assertFalse(reversion.available(2_000))
    }

    @Test fun hailsOwnBatterySaverChangeOpensAShortWindowAndNeverShortensAChargerWindow() {
        val reversion = AsusSelectorPolicy.PowerSourceReversion(windowMs = 20_000L)
        reversion.changed(1_000, forMs = 6_000)
        assertTrue(reversion.available(7_000))
        assertFalse(reversion.available(7_001))
        reversion.changed(10_000)
        reversion.changed(12_000, forMs = 6_000)
        assertTrue(reversion.available(30_000))
        assertFalse(reversion.available(30_001))
        reversion.consume()
        assertFalse(reversion.available(13_000))
    }

    @Test fun batterySaverTurningOnAllowsTheRemainingAttemptWithoutTheCooldown() {
        val retry = AsusSelectorPolicy.ActivationRetry()
        retry.failed(5, 1_000)
        assertTrue(retry.blocked(5, 1_001))
        retry.conditionsChanged(4)
        assertTrue("Another visit's change is unrelated", retry.blocked(5, 1_001))
        retry.conditionsChanged(5)
        assertFalse(retry.blocked(5, 1_001))
        retry.failed(5, 2_000)
        retry.conditionsChanged(5)
        assertTrue("Two failures or a manual change end the visit's attempts", retry.blocked(5, 2_001))
        retry.failed(6, 3_000, external = true)
        retry.conditionsChanged(6)
        assertTrue(retry.blocked(6, 90_000))
    }

    @Test fun anotherCompleteProfileIsRecognizedButPartialAndXModeStatesAreNot() {
        assertTrue(AsusSelectorPolicy.Selectors(12, 12, 0).otherProfile(9, 11))
        for (state in listOf(
            AsusSelectorPolicy.Selectors(9, 9, 0),
            AsusSelectorPolicy.Selectors(11, 11, 0),
            AsusSelectorPolicy.Selectors(12, 11, 0),
            AsusSelectorPolicy.Selectors(5, 5, 1),
            AsusSelectorPolicy.Selectors(12, 12, null),
            AsusSelectorPolicy.Selectors(null, null, 0)
        )) assertFalse("$state", state.otherProfile(9, 11))
    }

    @Test fun transientMatchesMustSettleAgain() {
        val confirmation = AsusSelectorPolicy.Confirmation()
        assertFalse(confirmation.sample(true))
        assertFalse(confirmation.sample(true))
        assertFalse(confirmation.sample(false))
        assertFalse(confirmation.sample(true))
        assertFalse(confirmation.sample(true))
        assertTrue(confirmation.sample(true))
    }

    @Test fun retriesPermitOnlyKnownPairValues() {
        val permitted = listOf(
            AsusSelectorPolicy.Selectors(9, 9, 0),
            AsusSelectorPolicy.Selectors(11, 9, 0),
            AsusSelectorPolicy.Selectors(9, 11, 0),
            AsusSelectorPolicy.Selectors(11, 11, 0)
        )
        permitted.forEach { assertTrue(it.permits(9, 11)) }
        listOf(
            AsusSelectorPolicy.Selectors(5, 5, 1),
            AsusSelectorPolicy.Selectors(9, 9, null),
            AsusSelectorPolicy.Selectors(9, 7, 0),
            AsusSelectorPolicy.Selectors(null, 11, 0)
        ).forEach { assertFalse(it.permits(9, 11)) }
        assertEquals(3, AsusSelectorPolicy.MAX_ATTEMPTS)
    }

    @Test fun recognizesCapturedModesAndPartialTransitions() {
        val dynamic = AsusSelectorPolicy.Selectors(9, 9, 0)
        val ultra = AsusSelectorPolicy.Selectors(11, 11, 0)
        val partial = AsusSelectorPolicy.Selectors(11, 9, 0)
        assertEquals(RogNativeMode.DYNAMIC, dynamic.mode)
        assertEquals(RogNativeMode.ULTRA_DURABLE, ultra.mode)
        assertNull(partial.mode)
        assertTrue(partial.permits(9, 11))
        assertFalse(partial.permits(9, 5))
    }

    @Test fun manualXAndUnknownGameStateBlockAllWrites() {
        for (state in listOf(
            AsusSelectorPolicy.Selectors(5, 5, 1),
            AsusSelectorPolicy.Selectors(11, 5, 0),
            AsusSelectorPolicy.Selectors(9, 9, 1),
            AsusSelectorPolicy.Selectors(9, 9, null),
            AsusSelectorPolicy.Selectors(null, 9, 0)
        )) {
            assertFalse(state.permits(9, 11))
        }
        assertEquals(RogNativeMode.X_MODE, AsusSelectorPolicy.Selectors(5, 5, 1).mode)
        assertTrue(AsusSelectorPolicy.Selectors(5, 5, 1).xModeSelected)
        assertFalse(AsusSelectorPolicy.Selectors(9, 9, null).xModeSelected)
        assertTrue(AsusSelectorPolicy.Selectors(9, 9, null).xModePossible)
    }

    @Test fun onlyFocusedUnblockedDynamicMayAcquire() {
        assertTrue(AsusSelectorPolicy.shouldAcquire(true, RogNativeMode.DYNAMIC, false))
        assertFalse(AsusSelectorPolicy.shouldAcquire(false, RogNativeMode.ULTRA_DURABLE, false))
        assertFalse(AsusSelectorPolicy.shouldAcquire(true, RogNativeMode.X_MODE, false))
        assertFalse(AsusSelectorPolicy.shouldAcquire(true, RogNativeMode.DYNAMIC, true))
        assertFalse(AsusSelectorPolicy.shouldAcquire(true, null, false))
    }

    @Test fun resumesOnlyOwnedKnownTransitionsWhileActive() {
        val partial = AsusSelectorPolicy.Selectors(11, 9, 0)
        assertTrue(AsusSelectorPolicy.canResume(true, true, partial, false))
        assertFalse(AsusSelectorPolicy.canResume(true, true, AsusSelectorPolicy.Selectors(9, 9, 0), false))
        assertFalse(AsusSelectorPolicy.canResume(false, true, partial, false))
        assertFalse(AsusSelectorPolicy.canResume(true, false, partial, false))
        assertFalse(AsusSelectorPolicy.canResume(true, true, partial, true))
        assertFalse(AsusSelectorPolicy.canResume(true, true, AsusSelectorPolicy.Selectors(5, 9, 1), false))
        assertFalse(AsusSelectorPolicy.canResume(true, true, AsusSelectorPolicy.Selectors(11, 9, null), false))
    }

    @Test fun lateAndroidChangesRequireAnObservedDynamicBaselineAndMatchingSession() {
        for (partial in listOf(AsusSelectorPolicy.Selectors(9, 11, 0), AsusSelectorPolicy.Selectors(11, 9, 0))) {
            assertTrue(AsusSelectorPolicy.changedByAndroid(17L, 17L, partial, immediate = false))
            assertFalse(AsusSelectorPolicy.changedByAndroid(null, 17L, partial, immediate = false))
            assertFalse(AsusSelectorPolicy.changedByAndroid(17L, 18L, partial, immediate = false))
        }
        val ultra = AsusSelectorPolicy.Selectors(11, 11, 0)
        assertTrue(AsusSelectorPolicy.changedByAndroid(17L, 17L, ultra, immediate = true))
        // A complete profile selected later may be manual and should not be restored by Hail.
        assertFalse(AsusSelectorPolicy.changedByAndroid(17L, 17L, ultra, immediate = false))
        for (other in listOf(
            AsusSelectorPolicy.Selectors(9, 9, 0),
            AsusSelectorPolicy.Selectors(9, 5, 0),
            AsusSelectorPolicy.Selectors(11, 11, 1),
            AsusSelectorPolicy.Selectors(11, null, 0),
            AsusSelectorPolicy.Selectors(9, 11, null)
        )) {
            assertFalse(AsusSelectorPolicy.changedByAndroid(17L, 17L, other, immediate = true))
            assertFalse(AsusSelectorPolicy.changedByAndroid(17L, 17L, other, immediate = false))
        }
    }

    @Test fun androidRevertingBeforeTheFirstAsusRequestDoesNotSuppressTheWholeVisit() {
        val dynamic = AsusSelectorPolicy.Selectors(9, 9, 0)
        assertTrue(AsusSelectorPolicy.canResume(true, true, dynamic, false, freshAndroidRequest = true))
        assertFalse(AsusSelectorPolicy.canResume(true, true, dynamic, false, freshAndroidRequest = false))
        assertFalse(AsusSelectorPolicy.canResume(true, false, dynamic, false, freshAndroidRequest = true))
        assertFalse(AsusSelectorPolicy.canResume(true, true, dynamic, true, freshAndroidRequest = true))
        assertFalse(AsusSelectorPolicy.canResume(false, true, dynamic, false, freshAndroidRequest = true))
        assertFalse(AsusSelectorPolicy.canResume(true, true, AsusSelectorPolicy.Selectors(5, 5, 1),
            false, freshAndroidRequest = true))
    }

    @Test fun confirmationIsReusableOnlyWhileThePairAndSessionAreStable() {
        val readback = AsusSelectorPolicy.UltraReadback()
        val ultra = AsusSelectorPolicy.Selectors(11, 11, 0)
        assertFalse(readback.stillConfirmed(1L, ultra))
        readback.confirmed(1L)
        assertTrue(readback.stillConfirmed(1L, ultra))
        assertTrue(readback.stillConfirmed(1L, ultra))
        assertFalse(readback.stillConfirmed(2L, ultra))
        for (changed in listOf(
            AsusSelectorPolicy.Selectors(11, 9, 0),
            AsusSelectorPolicy.Selectors(5, 5, 1),
            AsusSelectorPolicy.Selectors(11, 11, null),
            AsusSelectorPolicy.Selectors(9, 9, 0)
        )) {
            readback.confirmed(2L)
            assertFalse(readback.stillConfirmed(2L, changed))
            assertFalse(readback.stillConfirmed(2L, ultra))
        }
        readback.confirmed(2L)
        readback.reset()
        assertFalse(readback.stillConfirmed(2L, ultra))
    }

    @Test fun onlyMatchingPairedLeasesAreOwned() {
        val keys = setOf("global", "system")
        val leases = keys.map { PowerLease(it, "9", "11", "firmware", 2000, 1) }
        assertTrue(AsusSelectorPolicy.ownsUltra(leases, keys, "firmware", 2000))
        assertFalse(AsusSelectorPolicy.ownsUltra(leases, keys, "other", 2000))
        assertFalse(AsusSelectorPolicy.ownsUltra(leases, keys, "firmware", null))
        assertFalse(AsusSelectorPolicy.ownsUltra(leases.take(1), keys, "firmware", 2000))
    }
}
