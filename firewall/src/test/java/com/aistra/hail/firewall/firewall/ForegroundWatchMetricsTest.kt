package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundWatchMetricsTest {
    @Test fun repeatedUnlocksArePlannedSubscriptionsNotCrashesOrRecovery() {
        val metrics = ForegroundWatchMetrics()
        repeat(24) { index ->
            metrics.started(index.toLong(), "OBSERVE_EVENTS")
            metrics.completed(index.toLong(), true)
        }
        val state = metrics.snapshot()
        assertEquals(24, state.startAttempts)
        assertEquals(24, state.plannedStarts)
        assertEquals(24, state.successfulSubscriptions)
        assertEquals(0, state.failedStarts)
        assertEquals(0, state.recoveryAttempts)
        assertEquals(0, state.binderInvalidations)
        assertEquals(0, state.subscriptionFailures)
    }

    @Test fun synchronousAndLateDuplicateFailuresCannotDoubleCountAStart() {
        val metrics = ForegroundWatchMetrics()
        metrics.started(1, "START_REQUEST")
        metrics.completed(1, false)
        metrics.completed(1, false)
        metrics.completed(1, true)
        metrics.cancelled(1)
        assertEquals(1, metrics.snapshot().failedStarts)
        assertEquals(0, metrics.snapshot().successfulSubscriptions)
        assertEquals(0, metrics.snapshot().cancelledStarts)
    }

    @Test fun cancelledOldGenerationDoesNotCountAsSuccessWhenReplacementStarts() {
        val metrics = ForegroundWatchMetrics()
        metrics.started(1, "START_REQUEST")
        metrics.cancelled(1)
        metrics.started(2, "MODE_CHANGED")
        metrics.completed(1, true)
        metrics.completed(2, true)
        assertEquals(1, metrics.snapshot().cancelledStarts)
        assertEquals(1, metrics.snapshot().successfulSubscriptions)
        assertEquals(0, metrics.snapshot().failedStarts)
    }

    @Test fun lossAndStalenessHaveSeparateRecoveryEvidence() {
        val metrics = ForegroundWatchMetrics()
        metrics.binderInvalidated()
        metrics.subscriptionFailed()
        metrics.started(1, "DISCONNECTED")
        metrics.completed(1, true)
        metrics.started(2, "STALE_SUBSCRIPTION")
        metrics.completed(2, false)
        val state = metrics.snapshot()
        assertEquals(2, state.recoveryAttempts)
        assertEquals(0, state.plannedStarts)
        assertEquals(1, state.binderInvalidations)
        assertEquals(1, state.subscriptionFailures)
        assertEquals(1, state.staleRecoveries)
        assertEquals(1, state.disconnectedRecoveries)
        assertEquals(1, state.failedStarts)
    }
}
