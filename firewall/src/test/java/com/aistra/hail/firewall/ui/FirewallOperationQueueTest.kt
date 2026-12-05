package com.aistra.hail.firewall.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FirewallOperationQueueTest {
    @Test fun destroyedObserverDoesNotCancelAnAcceptedChange() = runBlocking {
        val application = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val queue = FirewallOperationQueue(application)
            val release = CompletableDeferred<Unit>()
            var finished = false
            val operation = queue.submit({}, { finished = true }) { release.await(); "verified" }
            val observer = launch(start = CoroutineStart.UNDISPATCHED) { operation.await() }
            observer.cancel()
            assertTrue(operation.isActive)
            release.complete(Unit)
            assertEquals("verified", operation.await())
            assertTrue(finished)
        } finally { application.cancel() }
    }

    @Test fun rapidTapsResolveIntentInExecutionOrderAndOneFailureDoesNotKillQueue() = runBlocking {
        val application = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val queue = FirewallOperationQueue(application)
            val release = CompletableDeferred<Unit>()
            var intent = false
            val observed = mutableListOf<Boolean>()
            fun tap() = queue.submit({}, {}) {
                val next = !intent
                observed.add(next)
                if (next) release.await()
                intent = next
                next
            }
            val first = tap()
            val second = tap()
            assertEquals(listOf(true), observed)
            release.complete(Unit)
            assertTrue(first.await())
            assertFalse(second.await())
            assertEquals(listOf(true, false), observed)
            val failed = queue.submit({}, {}) { throw IllegalStateException("fixture") }
            assertTrue(runCatching { failed.await() }.isFailure)
            assertTrue(tap().await())
        } finally { application.cancel() }
    }
}
