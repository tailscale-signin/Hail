package com.aistra.hail.firewall.firewall

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A single remote subscription owns its registration and retirement until both finish.
 * Caller timeout never frees a hung Binder transaction's slot. No remote call runs
 * under either this guard's monitor or the watcher's lifecycle monitor.
 */
internal class BoundedForegroundRegistration(
    private val scope: CoroutineScope,
    private val timeoutMillis: Long,
    private val reportFailure: (Throwable) -> Unit = {}
) {
    enum class Phase { IDLE, STARTING, ACTIVE, RETIRING, RETIREMENT_FAILED }
    data class Snapshot(val generation: Long?, val phase: Phase)

    private class Registration(val generation: Long, val mayStart: () -> Boolean,
        val start: () -> Unit, val stop: () -> Unit) {
        val ready = CompletableDeferred<Boolean>()
        val release = CompletableDeferred<Unit>()
        val retired = CompletableDeferred<Unit>()
        val retry = Channel<Unit>(Channel.CONFLATED)
        var phase = Phase.STARTING
    }

    private val monitor = Any()
    private var current: Registration? = null

    fun snapshot(): Snapshot = synchronized(monitor) {
        Snapshot(current?.generation, current?.phase ?: Phase.IDLE)
    }

    /** A stale owner cannot stop a replacement subscription. This never calls Binder. */
    fun stop(generation: Long): Boolean = synchronized(monitor) {
        val registration = current?.takeIf { it.generation == generation } ?: return@synchronized false
        registration.release.complete(Unit)
        true
    }

    suspend fun start(generation: Long, mayStart: () -> Boolean,
        start: () -> Unit, stop: () -> Unit): Boolean {
        var owned: Registration? = null
        try {
            val accepted = withTimeoutOrNull(timeoutMillis) {
                while (owned == null) {
                    val previous = synchronized(monitor) {
                        current ?: Registration(generation, mayStart, start, stop).also {
                            current = it
                            owned = it
                        }
                    }
                    if (owned != null) {
                        // Application-owned work survives caller cancellation so a
                        // late successful registration is retired before replacement.
                        scope.launch { runRegistration(checkNotNull(owned)) }
                    } else {
                        // An active owner must first explicitly release its lease.
                        if (!previous.release.isCompleted) return@withTimeoutOrNull false
                        // One conflated retry only; failed retirement cannot grow a queue.
                        previous.retry.trySend(Unit)
                        previous.retired.await()
                    }
                }
                checkNotNull(owned).ready.await()
            } == true
            if (!accepted) owned?.release?.complete(Unit)
            return accepted
        } catch (failure: Throwable) {
            owned?.release?.complete(Unit)
            throw failure
        }
    }

    private suspend fun runRegistration(registration: Registration) {
        var attempted = false
        try {
            if (!registration.release.isCompleted && registration.mayStart()) {
                attempted = true
                registration.start()
                if (!registration.release.isCompleted) {
                    phase(registration, Phase.ACTIVE)
                    registration.ready.complete(true)
                    registration.release.await()
                }
            }
        } catch (failure: Throwable) {
            registration.ready.completeExceptionally(failure)
            if (failure !is Exception && failure !is LinkageError) throw failure
            reportFailure(failure)
        } finally {
            registration.release.complete(Unit)
            registration.ready.complete(false)
            if (attempted) retire(registration)
            synchronized(monitor) { if (current === registration) current = null }
            registration.retry.close()
            registration.retired.complete(Unit)
        }
    }

    private suspend fun retire(registration: Registration) {
        while (true) {
            phase(registration, Phase.RETIRING)
            try {
                registration.stop()
                return
            } catch (failure: Throwable) {
                if (failure !is Exception && failure !is LinkageError) throw failure
                phase(registration, Phase.RETIREMENT_FAILED)
                reportFailure(failure)
                // A failed stop is not proof of retirement. Stay quarantined until
                // a later bounded start explicitly requests another cleanup attempt.
                registration.retry.receive()
            }
        }
    }

    private fun phase(registration: Registration, value: Phase) = synchronized(monitor) {
        if (current === registration) registration.phase = value
    }
}
