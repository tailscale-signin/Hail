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

    @Test fun repairsEitherDirectionAfterAsusResetsOneSelector() {
        val partial = AsusSelectorPolicy.Selectors(11, 9, 0)
        assertEquals(listOf(AsusSelectorPolicy.Selector.SYSTEM), AsusSelectorPolicy.writes(partial, 9, 11))
        assertEquals(listOf(AsusSelectorPolicy.Selector.GLOBAL), AsusSelectorPolicy.writes(partial, 11, 9))
        assertEquals(emptyList<AsusSelectorPolicy.Selector>(),
            AsusSelectorPolicy.writes(AsusSelectorPolicy.Selectors(9, 9, 0), 11, 9))
        assertNull(AsusSelectorPolicy.writes(AsusSelectorPolicy.Selectors(5, 5, 1), 11, 9))
        assertNull(AsusSelectorPolicy.writes(AsusSelectorPolicy.Selectors(9, 11, null), 11, 9))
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

    @Test fun onlyMatchingPairedLeasesAreOwned() {
        val keys = setOf("global", "system")
        val leases = keys.map { PowerLease(it, "9", "11", "firmware", 2000, 1) }
        assertTrue(AsusSelectorPolicy.ownsUltra(leases, keys, "firmware", 2000))
        assertFalse(AsusSelectorPolicy.ownsUltra(leases, keys, "other", 2000))
        assertFalse(AsusSelectorPolicy.ownsUltra(leases, keys, "firmware", null))
        assertFalse(AsusSelectorPolicy.ownsUltra(leases.take(1), keys, "firmware", 2000))
    }
}
