package com.aistra.hail.firewall.shizuku

import org.junit.Assert.*
import org.junit.Test

class FunctionalHelperHealthTest {
    private val initial = FunctionalHelperHealth.Epoch(1, 1)

    @Test fun lateOldHelperReplyCannotVerifyNewBinding() {
        val health = FunctionalHelperHealth()
        health.select(initial)
        health.invalidate()
        val replacement = FunctionalHelperHealth.Epoch(2, 2)
        health.select(replacement)
        assertFalse(health.record(initial, FunctionalHelperHealth.Status.RESPONSIVE, 20, 10))
        assertFalse(health.recentlyResponsive(replacement, 21, 1_000))
        assertTrue(health.record(replacement, FunctionalHelperHealth.Status.RESPONSIVE, 30, 2))
        assertTrue(health.recentlyResponsive(replacement, 31, 1_000))
    }

    @Test fun timeoutAndBusyNeverClaimResponsiveEvenWithLiveBinding() {
        val health = FunctionalHelperHealth()
        health.select(initial)
        for (status in listOf(FunctionalHelperHealth.Status.TIMED_OUT, FunctionalHelperHealth.Status.BUSY,
            FunctionalHelperHealth.Status.CAPABILITY_UNAVAILABLE, FunctionalHelperHealth.Status.FAILED)) {
            health.record(initial, status, 100, 20)
            assertFalse(health.recentlyResponsive(initial, 101, 1_000))
        }
    }

    @Test fun staleAndFutureEvidenceAreNeverFresh() {
        val health = FunctionalHelperHealth()
        health.select(initial)
        health.record(initial, FunctionalHelperHealth.Status.RESPONSIVE, 100, 10)
        assertFalse(health.recentlyResponsive(initial, 99, 1_000))
        assertTrue(health.recentlyResponsive(initial, 1_099, 1_000))
        assertFalse(health.recentlyResponsive(initial, 1_100, 1_000))
        assertFalse(health.recentlyResponsive(initial.copy(publication = 2), 101, 1_000))
    }
}
