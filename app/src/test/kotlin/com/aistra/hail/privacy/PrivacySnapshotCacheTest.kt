package com.aistra.hail.privacy

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PrivacySnapshotCacheTest {
    @Test fun concurrentReadersShareOneSnapshotAndNoBackgroundRefreshRuns() = runTest {
        var scans = 0
        val release = CompletableDeferred<Unit>()
        val cache = PrivacySnapshotCache<Int>({ 1L })
        val first = async { cache.load(false) { scans++; release.await(); 23 } }
        val second = async { cache.load(false) { scans++; 24 } }
        runCurrent()
        assertEquals(1, scans)
        release.complete(Unit)
        assertEquals(23, first.await())
        assertEquals(23, second.await())
        assertEquals(23, cache.load(false) { scans++; 25 })
        assertEquals(1, scans)
    }

    @Test fun packageInvalidationDuringCollectionCannotPublishStaleResult() = runTest {
        var scans = 0
        val cache = PrivacySnapshotCache<Int>({ 0L })
        assertEquals(2, cache.load(false) {
            scans++
            if (scans == 1) cache.invalidate()
            scans
        })
        assertEquals(2, cache.load(false) { 3 })
        assertEquals(2, scans)
    }

    @Test fun forcedRefreshWhileCollectionRunsIsCoalescedToTheNewestGeneration() = runTest {
        var scans = 0
        val release = CompletableDeferred<Unit>()
        val cache = PrivacySnapshotCache<Int>({ 0L })
        val first = async {
            cache.load(false) { scans++; if (scans == 1) release.await(); scans }
        }
        runCurrent()
        val forced = async { cache.load(true) { scans++; scans } }
        runCurrent()
        release.complete(Unit)
        assertEquals(2, first.await())
        assertEquals(2, forced.await())
        assertEquals(2, scans)
    }

    @Test fun cancelledOwnerReleasesTheScanForTheNextVisibleReader() = runTest {
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val cache = PrivacySnapshotCache<Int>({ 0L })
        val first = async { cache.load(false) { started.complete(Unit); never.await(); 1 } }
        started.await()
        first.cancelAndJoin()
        assertEquals(2, cache.load(false) { 2 })
    }

    @Test fun failedOrUnavailableInventoryDoesNotBecomeAUsableCachedSnapshot() = runTest {
        val cache = PrivacySnapshotCache<Int>({ 0L }, cacheable = { it >= 0 })
        assertTrue(runCatching { cache.load(false) { error("Unavailable source") } }.isFailure)
        assertEquals(-1, cache.load(false) { -1 })
        assertEquals(2, cache.load(false) { 2 })
        assertEquals(2, cache.load(false) { 3 })
    }

    @Test fun expirationRollbackAndCloseAllInvalidateTheSingleMemoryEntry() = runTest {
        var now = 100L
        var scans = 0
        val cache = PrivacySnapshotCache<Int>({ now }, maxAgeMillis = 1_000)
        suspend fun read() = cache.load(false) { ++scans }
        assertEquals(1, read())
        now = 1_099
        assertEquals(1, read())
        now = 1_100
        assertEquals(2, read())
        now = 99
        assertEquals(3, read())
        cache.clear()
        assertEquals(4, read())
    }
}
