package com.aistra.hail.firewall.utils

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfileSnapshotCacheTest {
    @Test fun concurrentReadersShareWorkAndOneCancelledReaderDoesNotCancelScan() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val cache = ProfileSnapshotCache<String>(scope, { 0L })
            val release = CompletableDeferred<Unit>()
            var calls = 0
            val load: suspend () -> ProfileSnapshotCache.Loaded<String> = {
                calls++
                release.await()
                ProfileSnapshotCache.Loaded("current", true)
            }
            val first = async(start = CoroutineStart.UNDISPATCHED) { cache.read(loader = load) }
            val second = async(start = CoroutineStart.UNDISPATCHED) { cache.read(forceRefresh = true, loader = load) }
            assertEquals(1, calls)
            first.cancel()
            release.complete(Unit)
            val result = second.await()
            assertTrue(result.fresh)
            assertEquals("current", result.value)
            assertEquals(1, calls)
        } finally {
            scope.cancel()
        }
    }

    @Test fun failureBackoffIsBoundedAndCannotMarkRetainedDataFresh() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var now = 0L
            var calls = 0
            val cache = ProfileSnapshotCache<String>(scope, { now })
            cache.seed("old profile")
            val load: suspend () -> ProfileSnapshotCache.Loaded<String> = {
                calls++
                ProfileSnapshotCache.Loaded(null, false)
            }
            for ((index, interval) in listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L).withIndex()) {
                val result = cache.read(loader = load)
                assertFalse(result.fresh)
                assertEquals("old profile", result.value)
                assertEquals(index + 1, calls)
                now += interval - 1
                repeat(20) { assertFalse(cache.read(loader = load).fresh) }
                assertEquals(index + 1, calls)
                now++
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun explicitRefreshAndReconnectBypassFailureBackoff() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val cache = ProfileSnapshotCache<String>(scope, { 0L })
            var calls = 0
            val fail: suspend () -> ProfileSnapshotCache.Loaded<String> = {
                calls++
                ProfileSnapshotCache.Loaded(null, false)
            }
            cache.read(loader = fail)
            cache.read(loader = fail)
            assertEquals(1, calls)
            cache.read(forceRefresh = true, loader = fail)
            assertEquals(2, calls)
            cache.invalidate()
            val reconnected = cache.read { calls++; ProfileSnapshotCache.Loaded("reconnected", true) }
            assertEquals(3, calls)
            assertTrue(reconnected.fresh)
        } finally {
            scope.cancel()
        }
    }

    @Test fun invalidationDuringScanDiscardsOldGenerationAndReadsAgain() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val cache = ProfileSnapshotCache<String>(scope, { 0L })
            val release = CompletableDeferred<Unit>()
            var calls = 0
            val result = async(start = CoroutineStart.UNDISPATCHED) {
                cache.read {
                    if (++calls == 1) {
                        release.await()
                        ProfileSnapshotCache.Loaded("obsolete", true)
                    } else ProfileSnapshotCache.Loaded("new generation", true)
                }
            }
            cache.invalidate()
            release.complete(Unit)
            assertEquals("new generation", result.await().value)
            assertEquals(2, calls)
        } finally {
            scope.cancel()
        }
    }

    @Test fun expiredSnapshotsAreRefreshedAndLateReadersCannotPublishOverNewerData() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var now = 0L
            var calls = 0
            val cache = ProfileSnapshotCache<String>(scope, { now }, freshnessMs = 100)
            val load: suspend () -> ProfileSnapshotCache.Loaded<String> = {
                ProfileSnapshotCache.Loaded("snapshot ${++calls}", true)
            }
            val first = cache.read(loader = load)
            now = 99
            assertEquals(first, cache.read(loader = load))
            now = 100
            val second = cache.read(loader = load)
            assertEquals(2, calls)
            var published: String? = null
            assertFalse(cache.publishIfCurrent(first) { published = it })
            assertNull(published)
            assertTrue(cache.publishIfCurrent(second) { published = it })
            assertEquals("snapshot 2", published)
        } finally {
            scope.cancel()
        }
    }

    @Test fun partialProfileResultRetainsDisplayDataWithoutAuthorizingRules() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val cache = ProfileSnapshotCache<String>(scope, { 0L })
            val partial = cache.read { ProfileSnapshotCache.Loaded("partial with retained profiles", false) }
            assertFalse(partial.fresh)
            assertFalse(cache.publishIfCurrent(partial) {})
            assertEquals("partial with retained profiles", partial.value)
        } finally {
            scope.cancel()
        }
    }
}
