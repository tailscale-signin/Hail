package com.aistra.hail.firewall.firewall

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface DiagnosticSample<out T> {
    data class Value<T>(val value: T) : DiagnosticSample<T>
    data object Busy : DiagnosticSample<Nothing>
    data object TimedOut : DiagnosticSample<Nothing>
}

/** Optional telemetry must not keep a mutation caller waiting on an uninterruptible IPC. */
internal class BoundedDiagnosticProbe<T>(
    private val scope: CoroutineScope,
    private val timeoutMillis: Long
) {
    private val lock = Any()
    private var running: Deferred<T>? = null

    suspend fun sample(read: suspend () -> T): DiagnosticSample<T> {
        val task = synchronized(lock) {
            // A previous timed-out read may still own a binder thread. Do not enqueue
            // another one or report its eventual old counters as a current sample.
            if (running != null) return DiagnosticSample.Busy
            scope.async(start = CoroutineStart.LAZY) { read() }.also { running = it }
        }
        task.invokeOnCompletion {
            synchronized(lock) { if (running === task) running = null }
        }
        task.start()
        // The probe belongs to the supplied application scope, so timeout/cancellation
        // ends only this caller's wait. The slot stays occupied until the read finishes.
        return withTimeoutOrNull(timeoutMillis) { DiagnosticSample.Value(task.await()) }
            ?: DiagnosticSample.TimedOut
    }
}
