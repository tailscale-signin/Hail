package com.aistra.hail.privacy

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** One in-memory snapshot, with no timer, disk cache, usage history, or background task. */
internal class PrivacySnapshotCache<T>(
    private val clock: () -> Long,
    private val maxAgeMillis: Long = 60_000,
    private val cacheable: (T) -> Boolean = { true }
) {
    private data class Cached<T>(val generation: Long, val time: Long, val value: T)
    private val generation = AtomicLong()
    private val loadLock = Mutex()
    @Volatile private var cached: Cached<T>? = null

    fun invalidate() { generation.incrementAndGet() }

    fun clear() {
        invalidate()
        cached = null
    }

    suspend fun load(forceRefresh: Boolean, loader: suspend () -> T): T {
        if (forceRefresh) invalidate()
        return loadLock.withLock {
            while (true) {
                currentCoroutineContext().ensureActive()
                val expected = generation.get()
                val existing = cached
                if (existing != null && existing.generation == expected &&
                    clock() - existing.time in 0 until maxAgeMillis) {
                    return@withLock existing.value
                }
                val value = loader()
                currentCoroutineContext().ensureActive()
                // A package changed during collection. Re-read before publishing that result.
                if (generation.get() == expected) {
                    cached = if (cacheable(value)) Cached(expected, clock(), value) else null
                    return@withLock value
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }
    }
}
