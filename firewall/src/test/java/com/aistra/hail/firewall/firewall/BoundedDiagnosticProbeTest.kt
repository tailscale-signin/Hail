package com.aistra.hail.firewall.firewall

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class BoundedDiagnosticProbeTest {
    @Test fun timedOutUninterruptibleReadDoesNotAccumulateProbesOrReturnStaleCounters() = runBlocking {
        val application = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val release = CompletableDeferred<Unit>()
        try {
            val probe = BoundedDiagnosticProbe<String>(application, 25)
            var reads = 0
            val result = withTimeout(2_000) {
                probe.sample {
                    reads++
                    withContext(NonCancellable) { release.await() }
                    "old counters"
                }
            }
            assertEquals(DiagnosticSample.TimedOut, result)
            repeat(100) {
                assertEquals(DiagnosticSample.Busy, probe.sample { reads++; "queued counters" })
            }
            assertEquals("A stuck IPC may occupy only one probe", 1, reads)
            release.complete(Unit)
            assertEquals(DiagnosticSample.Value("fresh counters"), probe.sample { reads++; "fresh counters" })
            assertEquals(2, reads)
        } finally {
            release.complete(Unit)
            application.cancel()
        }
    }

    @Test fun callerCancellationDoesNotReleaseTheSlotBeforeTheReadActuallyFinishes() = runBlocking {
        val application = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val release = CompletableDeferred<Unit>()
        try {
            val probe = BoundedDiagnosticProbe<String>(application, 2_000)
            val started = CompletableDeferred<Unit>()
            val caller = launch(start = CoroutineStart.UNDISPATCHED) {
                probe.sample {
                    started.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    "detached read"
                }
            }
            started.await()
            caller.cancelAndJoin()
            assertEquals(DiagnosticSample.Busy, probe.sample { "must not run" })
            release.complete(Unit)
            assertEquals(DiagnosticSample.Value("next read"), probe.sample { "next read" })
        } finally {
            release.complete(Unit)
            application.cancel()
        }
    }

    @Test fun aFailedOptionalReadDoesNotDisableFutureProbes() = runBlocking {
        val application = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val probe = BoundedDiagnosticProbe<String>(application, 100)
            assertTrue(runCatching { probe.sample { error("diagnostic fixture") } }.isFailure)
            assertEquals(DiagnosticSample.Value("recovered"), probe.sample { "recovered" })
        } finally { application.cancel() }
    }
}
