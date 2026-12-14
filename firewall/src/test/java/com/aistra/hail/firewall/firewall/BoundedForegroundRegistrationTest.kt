package com.aistra.hail.firewall.firewall

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class BoundedForegroundRegistrationTest {
    @Test fun hungRegistrationOwnsOneSlotAndLateSuccessRetiresBeforeReplacement() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val release = CountDownLatch(1)
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val guard = BoundedForegroundRegistration(scope, 50)
        try {
            assertFalse(guard.start(1, { true }, {
                calls.add("start1")
                check(release.await(5, TimeUnit.SECONDS))
            }, { calls.add("stop1") }))
            repeat(5) {
                assertFalse(guard.start(2, { true }, { calls.add("must-not-start") }, {}))
            }
            assertEquals(listOf("start1"), calls.toList())
            assertEquals(1L, guard.snapshot().generation)
            release.countDown()
            awaitPhase(guard, BoundedForegroundRegistration.Phase.IDLE)
            assertTrue(guard.start(2, { true }, { calls.add("start2") }, { calls.add("stop2") }))
            assertFalse("An old callback cannot stop the replacement", guard.stop(1))
            assertEquals(BoundedForegroundRegistration.Phase.ACTIVE, guard.snapshot().phase)
            guard.stop(2)
            awaitPhase(guard, BoundedForegroundRegistration.Phase.IDLE)
            assertEquals(listOf("start1", "stop1", "start2", "stop2"), calls.toList())
        } finally { release.countDown(); scope.cancel() }
    }

    @Test fun hungRetirementDoesNotHoldLifecycleCallerOrAdmitNewRegistration() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val release = CountDownLatch(1)
        val stopEntered = CountDownLatch(1)
        val calls = AtomicInteger()
        val guard = BoundedForegroundRegistration(scope, 50)
        try {
            assertTrue(guard.start(1, { true }, { calls.incrementAndGet() }, {
                stopEntered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }))
            assertTrue(guard.stop(1))
            assertTrue(stopEntered.await(2, TimeUnit.SECONDS))
            repeat(5) { assertFalse(guard.start(2, { true }, { calls.incrementAndGet() }, {})) }
            assertEquals(1, calls.get())
            release.countDown()
            awaitPhase(guard, BoundedForegroundRegistration.Phase.IDLE)
            assertTrue(guard.start(2, { true }, { calls.incrementAndGet() }, {}))
            guard.stop(2)
            awaitPhase(guard, BoundedForegroundRegistration.Phase.IDLE)
            assertEquals(2, calls.get())
        } finally { release.countDown(); scope.cancel() }
    }

    @Test fun failedRetirementRemainsQuarantinedUntilConfirmedCleanup() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stops = AtomicInteger()
        val guard = BoundedForegroundRegistration(scope, 1_000)
        try {
            assertTrue(guard.start(1, { true }, {}, {
                if (stops.incrementAndGet() == 1) error("unconfirmed retirement")
            }))
            guard.stop(1)
            awaitPhase(guard, BoundedForegroundRegistration.Phase.RETIREMENT_FAILED)
            assertEquals(1L, guard.snapshot().generation)
            assertTrue(guard.start(2, { true }, { assertEquals(2, stops.get()) }, {}))
            guard.stop(2)
            awaitPhase(guard, BoundedForegroundRegistration.Phase.IDLE)
        } finally { scope.cancel() }
    }

    @Test fun callerCancellationStillRetiresItsLateRemoteRegistration() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stops = AtomicInteger()
        val guard = BoundedForegroundRegistration(scope, 5_000)
        try {
            val caller = launch(Dispatchers.Default) {
                guard.start(1, { true }, {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }, { stops.incrementAndGet() })
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            withTimeout(1_000) { caller.cancelAndJoin() }
            assertEquals(1L, guard.snapshot().generation)
            release.countDown()
            awaitPhase(guard, BoundedForegroundRegistration.Phase.IDLE)
            assertEquals(1, stops.get())
        } finally { release.countDown(); scope.cancel() }
    }

    @Test fun staleOrActiveOwnersCannotStartAnUnownedRemoteSubscription() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val guard = BoundedForegroundRegistration(scope, 1_000)
        val calls = AtomicInteger()
        try {
            assertFalse(guard.start(1, { false }, { calls.incrementAndGet() }, { calls.incrementAndGet() }))
            awaitPhase(guard, BoundedForegroundRegistration.Phase.IDLE)
            assertEquals(0, calls.get())
            assertTrue(guard.start(2, { true }, { calls.incrementAndGet() }, {}))
            assertFalse(guard.start(3, { true }, { calls.incrementAndGet() }, {}))
            assertEquals(1, calls.get())
            guard.stop(2)
            awaitPhase(guard, BoundedForegroundRegistration.Phase.IDLE)
        } finally { scope.cancel() }
    }

    private suspend fun awaitPhase(guard: BoundedForegroundRegistration,
        expected: BoundedForegroundRegistration.Phase) = withTimeout(2_000) {
        while (guard.snapshot().phase != expected) delay(1)
    }
}
