package com.aistra.hail.firewall.utils

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/** Shares a profile scan across readers without letting one cancelled screen cancel it for everyone. */
internal class ProfileSnapshotCache<T : Any>(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val freshnessMs: Long = 30_000L,
    private val firstRetryMs: Long = 1_000L,
    private val maxRetryMs: Long = 30_000L
) {
    data class Loaded<T>(val value: T?, val complete: Boolean)
    data class Read<T>(val value: T?, val fresh: Boolean, internal val generation: Long)
    private data class Attempt(val generation: Long)

    private val lock = Any()
    private var generation = 1L
    private var value: T? = null
    private var successfulGeneration = 0L
    private var successfulAt = Long.MIN_VALUE
    private var failureGeneration = 0L
    private var consecutiveFailures = 0
    private var retryAt = Long.MIN_VALUE
    private var flight: Deferred<Attempt>? = null

    init {
        require(freshnessMs > 0 && firstRetryMs > 0 && maxRetryMs >= firstRetryMs)
    }

    fun seed(fallback: T?) = synchronized(lock) {
        if (value == null) value = fallback
    }

    fun invalidate() = synchronized(lock) {
        generation++
        consecutiveFailures = 0
        retryAt = Long.MIN_VALUE
    }

    /** The cache cannot publish an older reader's disk/display copy after a newer scan has completed. */
    fun publishIfCurrent(read: Read<T>, publish: (T) -> Unit): Boolean = synchronized(lock) {
        if (read.generation != generation || read.value !== value) return@synchronized false
        value?.let(publish)
        read.fresh && fresh(now())
    }

    private fun fresh(at: Long): Boolean = value != null && successfulGeneration == generation &&
        at >= successfulAt && at - successfulAt < freshnessMs

    suspend fun read(forceRefresh: Boolean = false, loader: suspend () -> Loaded<T>): Read<T> {
        var force = forceRefresh
        // An invalidation during the shared scan gets one new scan. Continuous change stays unverified.
        repeat(2) {
            var cached: Read<T>? = null
            val pending = synchronized(lock) {
                val at = now()
                when {
                    !force && fresh(at) -> {
                        cached = Read(value, true, generation)
                        null
                    }
                    flight?.isCompleted == false -> flight
                    !force && failureGeneration == generation && at < retryAt -> {
                        cached = Read(value, false, generation)
                        null
                    }
                    else -> {
                        val startedGeneration = generation
                        scope.async(start = CoroutineStart.LAZY) {
                            val loaded = loader()
                            synchronized(lock) {
                                if (generation == startedGeneration) {
                                    loaded.value?.let { value = it }
                                    if (loaded.complete && loaded.value != null) {
                                        successfulGeneration = startedGeneration
                                        successfulAt = now()
                                        failureGeneration = 0L
                                        consecutiveFailures = 0
                                        retryAt = Long.MIN_VALUE
                                    } else {
                                        successfulGeneration = 0L
                                        failureGeneration = startedGeneration
                                        consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(31)
                                        val multiplier = 1L shl (consecutiveFailures - 1).coerceAtMost(30)
                                        val retry = if (multiplier > maxRetryMs / firstRetryMs) maxRetryMs
                                            else (firstRetryMs * multiplier).coerceAtMost(maxRetryMs)
                                        retryAt = now().let { time ->
                                            if (time > Long.MAX_VALUE - retry) Long.MAX_VALUE else time + retry
                                        }
                                    }
                                }
                            }
                            Attempt(startedGeneration)
                        }.also { flight = it; it.start() }
                    }
                }
            }
            cached?.let { return it }
            val completed = requireNotNull(pending).await()
            synchronized(lock) {
                if (completed.generation == generation) return Read(value, fresh(now()), generation)
            }
            force = false
        }
        return synchronized(lock) { Read(value, false, generation) }
    }
}
