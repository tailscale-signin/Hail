package com.aistra.hail.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PriorityMutationGateTest {
    private val background = PriorityMutationGate.Priority.BACKGROUND
    private val automatic = PriorityMutationGate.Priority.AUTOMATIC
    private val launchPriority = PriorityMutationGate.Priority.LAUNCH

    @Test fun launchPassesUnrelatedQueuedWorkButNotAnEarlierOverlappingRequest() = runTest {
        val gate = PriorityMutationGate()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        launch { gate.withLock(background) { order.add("active"); release.await() } }
        runCurrent()
        launch { gate.withLock(background) { order.add("maintenance") } }
        launch { gate.withLock(automatic, setOf("a")) { order.add("freeze-a") } }
        launch { gate.withLock(launchPriority, setOf("a")) { order.add("launch-a") } }
        launch { gate.withLock(launchPriority, setOf("b")) { order.add("launch-b") } }
        runCurrent()
        assertEquals(listOf("active"), order)
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf("active", "launch-b", "freeze-a", "launch-a", "maintenance"), order)
    }

    @Test fun cancellationWhileQueuedDoesNotStrandTheGate() = runTest {
        val gate = PriorityMutationGate()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        launch { gate.withLock { release.await() } }
        runCurrent()
        val cancelled = launch { gate.withLock(launchPriority, setOf("a")) { order.add("cancelled") } }
        runCurrent()
        cancelled.cancelAndJoin()
        launch { gate.withLock(launchPriority, setOf("a")) { order.add("next") } }
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf("next"), order)
    }

    @Test fun failureReleasesGate() = runTest {
        val gate = PriorityMutationGate()
        try { gate.withLock { error("expected") } } catch (_: IllegalStateException) { }
        assertEquals(42, gate.withLock { 42 })
    }

    @Test fun queuedCancellationAndFailureKeepHoldTimeSeparateFromQueueTime() = runTest {
        var clock = 0L
        val gate = PriorityMutationGate { clock }
        val release = CompletableDeferred<Unit>()
        launch { gate.withLock { release.await() } }
        runCurrent()
        assertEquals(true, gate.stats().running)
        clock = 5_000_000
        val cancelled = launch { gate.withLock { error("A cancelled queued request must not run") } }
        runCurrent()
        assertEquals(1, gate.stats().waiting)
        clock = 9_000_000
        cancelled.cancelAndJoin()
        assertEquals(1L, gate.stats().cancellations)
        assertEquals(0L, gate.stats().completedHolds)
        clock = 12_000_000
        release.complete(Unit)
        runCurrent()
        assertEquals(false, gate.stats().running)
        assertEquals(12L, gate.stats().totalHoldMs)
        assertEquals(0L, gate.stats().totalWaitMs)
        try { gate.withLock { clock = 15_000_000; error("expected") } } catch (_: IllegalStateException) { }
        assertEquals(2L, gate.stats().completedHolds)
        assertEquals(15L, gate.stats().totalHoldMs)
        assertEquals(12L, gate.stats().maximumHoldMs)
    }
}
