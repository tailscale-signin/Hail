package com.aistra.hail.utils

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SharedLoadTest {
    @Test(timeout = 5000) fun cancelledRowDoesNotCancelTheDecodeSharedByAnotherRow() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val shared = SharedLoad<String, Int>(owner, cancelWhenUnused = true)
            val starts = AtomicInteger()
            val began = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val load: suspend () -> Int = { starts.incrementAndGet(); began.complete(Unit); finish.await(); 7 }
            val recycled = async(start = CoroutineStart.UNDISPATCHED) { shared.await("icon", load) }
            began.await()
            val visible = async(start = CoroutineStart.UNDISPATCHED) { shared.await("icon", load) }
            recycled.cancelAndJoin()
            assertEquals(1, starts.get())
            finish.complete(Unit)
            assertEquals(7, visible.await())
            assertEquals(1, starts.get())
        } finally { owner.cancel() }
    }

    @Test(timeout = 5000) fun offscreenDecodeWithNoConsumersIsCancelledAndRetryable() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val shared = SharedLoad<String, Int>(owner, cancelWhenUnused = true)
            val began = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val consumer = async(start = CoroutineStart.UNDISPATCHED) {
                shared.await("offscreen") {
                    try { began.complete(Unit); awaitCancellation() } finally { stopped.complete(Unit) }
                }
            }
            began.await()
            consumer.cancelAndJoin()
            stopped.await()
            assertEquals(4, shared.await("offscreen") { 4 })
        } finally { owner.cancel() }
    }

    @Test(timeout = 5000) fun failedLoadCanBeRetriedAndIndependentKeysDoNotBlock() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val shared = SharedLoad<String, Int>(owner)
            assertTrue(runCatching { shared.await("broken") { error("decoder failed") } }.isFailure)
            assertEquals(9, shared.await("broken") { 9 })
            val gate = CompletableDeferred<Unit>()
            val slow = async(start = CoroutineStart.UNDISPATCHED) { shared.await("slow") { gate.await(); 1 } }
            assertEquals(2, shared.await("fast") { 2 })
            gate.complete(Unit)
            assertEquals(1, slow.await())
        } finally { owner.cancel() }
    }
}
