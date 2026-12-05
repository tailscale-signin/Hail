package com.aistra.hail.ui.home

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HomeActionGateTest {
    private fun request(vararg packages: String, frozen: Boolean = true, mode: String = "shizuku_disable",
                        user: Int = 0, removeAfter: Boolean = false) =
        HomeActionGate.Request(packages.toSet(), frozen, mode, user, removeAfter)

    @Test fun pendingPackagesRemainUntilAllOverlappingActionsFinish() = runTest {
        val gate = HomeActionGate()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val a = gate.launch(this, request("a", "b")) { first.await() }!!
        val b = gate.launch(this, request("b", "c", frozen = false)) { second.await() }!!
        assertEquals(setOf("a", "b", "c"), gate.state.value.pendingPackages)
        first.complete(Unit)
        a.join()
        assertEquals(setOf("b", "c"), gate.state.value.pendingPackages)
        second.complete(Unit)
        b.join()
        assertTrue(gate.state.value.pendingPackages.isEmpty())
    }

    @Test fun repeatedClicksBeforeDispatchRunOneActionAndOneFeedback() = runTest {
        val gate = HomeActionGate()
        val finish = CompletableDeferred<Unit>()
        var calls = 0
        var feedback = 0
        val first = gate.launch(this, request("a", "b")) { calls++; finish.await(); feedback++ }
        repeat(30) {
            assertNull(gate.launch(this, request("b", "a", "a")) { calls++; feedback++ })
        }
        assertEquals(1, gate.state.value.active)
        assertEquals(0, calls) // Admission happens before the queued coroutine starts.
        runCurrent()
        assertEquals(1, calls)
        finish.complete(Unit)
        first!!.join()
        assertEquals(1, feedback)
        assertEquals(HomeActionGate.State(active = 0, completed = 1), gate.state.value)
        assertNotNull(gate.launch(this, request("a", "b")) { calls++ })
        runCurrent()
        assertEquals(2, calls)
    }

    @Test fun oppositeThenOriginalIntentIsNotDropped() = runTest {
        val gate = HomeActionGate()
        val finish = CompletableDeferred<Unit>()
        val actions = listOf(request("a"), request("a", frozen = false), request("a"))
        actions.forEach { assertNotNull(gate.launch(this, it) { finish.await() }) }
        assertEquals(3, gate.state.value.active)
        assertNull(gate.launch(this, actions.last()) { fail("Identical latest intent must join") })
        finish.complete(Unit)
    }

    @Test fun partiallyOverlappingOppositeThenOriginalIntentIsNotDropped() = runTest {
        val gate = HomeActionGate()
        val finish = CompletableDeferred<Unit>()
        val actions = listOf(request("a", "b"), request("b", frozen = false), request("a", "b"))
        actions.forEach { assertNotNull(gate.launch(this, it) { finish.await() }) }
        assertEquals(3, gate.state.value.active)
        finish.complete(Unit)
    }

    @Test fun independentWorkDoesNotTurnRepeatedClickIntoAnotherAction() = runTest {
        val gate = HomeActionGate()
        val finish = CompletableDeferred<Unit>()
        assertNotNull(gate.launch(this, request("a")) { finish.await() })
        assertNotNull(gate.launch(this, request("b")) { finish.await() })
        assertNull(gate.launch(this, request("a")) { fail("No intervening change to a") })
        assertNotNull(gate.launch(this, request("a", "c")) { finish.await() })
        finish.complete(Unit)
    }

    @Test fun differentModeUserAndRemovalBehaviorRemainIndependent() = runTest {
        val gate = HomeActionGate()
        val finish = CompletableDeferred<Unit>()
        listOf(request("a"), request("a", mode = "su_disable"), request("a", user = 10),
            request("a", removeAfter = true)).forEach {
            assertNotNull(gate.launch(this, it) { finish.await() })
        }
        assertEquals(4, gate.state.value.active)
        finish.complete(Unit)
    }

    @Test fun completedLaterIntentStillBreaksAnOlderInFlightMatch() = runTest {
        val gate = HomeActionGate()
        val finish = CompletableDeferred<Unit>()
        gate.launch(this, request("a", "b")) { finish.await() }
        gate.launch(this, request("b", frozen = false)) {}!!.join()
        assertNotNull(gate.launch(this, request("a", "b")) { finish.await() })
        finish.complete(Unit)
    }

    @Test fun mutableSelectionIsCapturedAtAdmission() = runTest {
        val gate = HomeActionGate()
        val finish = CompletableDeferred<Unit>()
        val packages = mutableSetOf("a")
        gate.launch(this, HomeActionGate.Request(packages, true, "shizuku_disable", 0)) { finish.await() }
        packages.add("b")
        assertTrue(gate.wouldJoin(request("a")))
        assertFalse(gate.wouldJoin(request("a", "b")))
        finish.complete(Unit)
    }

    @Test fun canceledBeforeDispatchReleasesAdmissionWithoutRunningAction() = runTest {
        val gate = HomeActionGate()
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        var calls = 0
        gate.launch(owner, request("a")) { calls++ }
        owner.cancel()
        runCurrent()
        assertEquals(0, calls)
        assertEquals(HomeActionGate.State(active = 0, completed = 1), gate.state.value)
        assertNotNull(gate.launch(this, request("a")) { calls++ })
        runCurrent()
        assertEquals(1, calls)
    }

    @Test fun alreadyCanceledOwnerCannotLeaveBusyStateOrBlockRetry() = runTest {
        val gate = HomeActionGate()
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { it.cancel() }
        gate.launch(owner, request("a")) { fail("Canceled owner must not run work") }!!.join()
        assertEquals(0, gate.state.value.active)
        assertFalse(gate.wouldJoin(request("a")))
    }

    @Test fun failureReleasesAdmissionAndDoesNotSwallowTheFailure() = runTest {
        val gate = HomeActionGate()
        val expected = IllegalStateException("test failure")
        var caught: Throwable? = null
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) +
            CoroutineExceptionHandler { _, error -> caught = error })
        try {
            gate.launch(owner, request("a")) { throw expected }!!.join()
            assertSame(expected, caught)
            assertEquals(0, gate.state.value.active)
            assertFalse(gate.wouldJoin(request("a")))
        } finally { owner.cancel() }
    }

    @Test fun replacementObserverSeesBusyAndCompletionAfterOriginalViewIsGone() = runTest {
        val gate = HomeActionGate()
        val finish = CompletableDeferred<Unit>()
        val originalStates = mutableListOf<HomeActionGate.State>()
        val original = backgroundScope.launch { gate.state.collect { originalStates.add(it) } }
        runCurrent()
        val operation = gate.launch(this, request("a")) { finish.await() }!!
        runCurrent()
        assertEquals(1, originalStates.last().active)
        original.cancel()
        runCurrent()
        val replacementStates = mutableListOf<HomeActionGate.State>()
        backgroundScope.launch { gate.state.collect { replacementStates.add(it) } }
        runCurrent()
        assertEquals(1, replacementStates.last().active)
        assertTrue(gate.wouldJoin(request("a")))
        finish.complete(Unit)
        operation.join()
        runCurrent()
        assertEquals(HomeActionGate.State(active = 0, completed = 1), replacementStates.last())
        assertEquals(1, originalStates.last().active)
    }
}
