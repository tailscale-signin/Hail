package com.aistra.hail.firewall.services

import org.junit.Assert.*
import org.junit.Test

class ForegroundDetectionLifecycleTest {
    private val start = ForegroundDetectionLifecycle.Action.START
    private val none = ForegroundDetectionLifecycle.Action.NONE
    private val wake = ForegroundDetectionLifecycle.Action.WAKE

    @Test fun immediateOptOutCannotStopAnUnacknowledgedForegroundStart() {
        val lifecycle = ForegroundDetectionLifecycle()
        assertEquals(start, lifecycle.request(true))
        assertEquals(none, lifecycle.request(false))
        assertFalse(lifecycle.canStop(lifecycle.request.revision))
        lifecycle.created(wantedAfterProcessRestart = true)
        assertFalse("Creation must preserve the already accepted opt-out", lifecycle.request.wanted)
        assertFalse(lifecycle.stopping(lifecycle.request.revision, accepted = true))
        lifecycle.acknowledged()
        assertTrue(lifecycle.stopping(lifecycle.request.revision, accepted = true))
        assertEquals(none, lifecycle.destroyed())
    }

    @Test fun repeatedRequestsReuseOnePendingStartAndOneRunningService() {
        val lifecycle = ForegroundDetectionLifecycle()
        assertEquals(start, lifecycle.request(true))
        repeat(5) { assertEquals(none, lifecycle.request(true)) }
        lifecycle.created(true)
        lifecycle.acknowledged()
        repeat(5) { assertEquals(wake, lifecycle.request(true)) }
        assertEquals(ForegroundDetectionLifecycle.Phase.RUNNING, lifecycle.phase)
    }

    @Test fun staleWorkerAndRejectedStartIdCannotDemoteANewerRequest() {
        val lifecycle = running()
        val oldRevision = lifecycle.request.revision
        assertEquals(wake, lifecycle.request(true))
        assertFalse(lifecycle.canStop(oldRevision))
        assertFalse(lifecycle.stopping(oldRevision, accepted = true))
        assertFalse(lifecycle.stopping(lifecycle.request.revision, accepted = false))
        assertEquals(ForegroundDetectionLifecycle.Phase.RUNNING, lifecycle.phase)
    }

    @Test fun requestDuringShutdownRestartsOnlyAfterTheOldInstanceIsDestroyed() {
        val lifecycle = running()
        lifecycle.request(false)
        assertTrue(lifecycle.stopping(lifecycle.request.revision, accepted = true))
        assertEquals(none, lifecycle.request(true))
        assertEquals(ForegroundDetectionLifecycle.Phase.STOPPING, lifecycle.phase)
        assertEquals(start, lifecycle.destroyed())
        assertEquals(ForegroundDetectionLifecycle.Phase.STARTING, lifecycle.phase)
        assertEquals(none, lifecycle.request(true))
    }

    @Test fun latestOptOutCancelsARestartQueuedDuringShutdown() {
        val lifecycle = running()
        assertTrue(lifecycle.stopping(lifecycle.request.revision, accepted = true))
        lifecycle.request(true)
        lifecycle.request(false)
        assertEquals(none, lifecycle.destroyed())
        assertEquals(ForegroundDetectionLifecycle.Phase.IDLE, lifecycle.phase)
    }

    @Test fun failedObserverDoesNotCreateAnAutomaticRestartLoop() {
        val lifecycle = running()
        assertTrue(lifecycle.request.wanted)
        assertTrue(lifecycle.stopping(lifecycle.request.revision, accepted = true))
        assertEquals(none, lifecycle.destroyed())
        assertEquals(start, lifecycle.request(true))
    }

    @Test fun rejectedStartCanBeRetriedByANewExternalRequest() {
        val lifecycle = ForegroundDetectionLifecycle()
        assertEquals(start, lifecycle.request(true))
        lifecycle.startFailed()
        assertEquals(ForegroundDetectionLifecycle.Phase.IDLE, lifecycle.phase)
        assertEquals(start, lifecycle.request(true))
    }

    @Test fun stickyRestartUsesCurrentPolicyAndStillAcknowledgesBeforeStopping() {
        val lifecycle = ForegroundDetectionLifecycle()
        lifecycle.created(wantedAfterProcessRestart = false)
        assertFalse(lifecycle.canStop(lifecycle.request.revision))
        lifecycle.acknowledged()
        assertTrue(lifecycle.stopping(lifecycle.request.revision, accepted = true))
        assertEquals(none, lifecycle.destroyed())
    }

    @Test fun promotionFailureWaitsForDestructionBeforeAnExplicitRetry() {
        val lifecycle = ForegroundDetectionLifecycle()
        lifecycle.request(true)
        lifecycle.created(true)
        lifecycle.promotionFailed()
        assertEquals(none, lifecycle.request(true))
        assertEquals(start, lifecycle.destroyed())
    }

    @Test fun manualOffDoesNotActivateForegroundEnforcementOrToastObservation() {
        assertFalse(ForegroundDetectionLifecycle.required(false, false, true, true, true))
        assertFalse(ForegroundDetectionLifecycle.required(false, true, false, true, true))
        assertFalse(ForegroundDetectionLifecycle.required(false, true, true, false, false))
        assertTrue(ForegroundDetectionLifecycle.required(false, true, true, true, false))
        assertTrue(ForegroundDetectionLifecycle.required(false, true, true, false, true))
    }

    @Test fun independentAutomationKeepsItsSharedObserverAfterManualAndToastOptOut() {
        assertTrue(ForegroundDetectionLifecycle.required(true, false, false, false, false))
        assertTrue(ForegroundDetectionLifecycle.required(true, false, true, false, false))
    }

    private fun running() = ForegroundDetectionLifecycle().apply {
        request(true)
        created(true)
        acknowledged()
    }
}
