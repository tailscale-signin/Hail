package com.aistra.hail.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FreezeReconcileRequestsTest {
    @Test fun broadcastsDuringDebounceAreConsumedByTheFirstScan() = runTest {
        val requests = FreezeReconcileRequests()
        requests.request(setOf("first"))
        val next = async { requests.awaitBatch() }
        runCurrent()
        advanceTimeBy(100)
        val changed = (0 until 353).map { "app.$it" }.toSet()
        changed.forEach { requests.request(setOf(it)) }
        requests.request(setOf("first"))
        advanceTimeBy(150)
        runCurrent()
        assertEquals(changed + "first", requireNotNull(next.await()).packages)
        assertFalse("A burst covered by this scan must not force another scan", requests.hasPending())
    }

    @Test fun eventDuringAnActiveScanSurvivesForTheTrailingScan() = runTest {
        val requests = FreezeReconcileRequests()
        requests.request(setOf("first"))
        val scanning = requireNotNull(requests.awaitBatch())
        // The scan has taken its immutable scope and is now reading Android.
        requests.request(setOf("late"))
        assertEquals(setOf("first"), scanning.packages)
        assertTrue(requests.hasPending())
        assertEquals(setOf("late"), requireNotNull(requests.awaitBatch()).packages)
        assertFalse(requests.hasPending())
    }

    @Test fun fullRequestCannotBeDowngradedByScopedEventsInTheDebounceWindow() = runTest {
        val requests = FreezeReconcileRequests()
        requests.request(setOf("before"))
        val next = async { requests.awaitBatch() }
        runCurrent()
        advanceTimeBy(100)
        requests.request()
        requests.request(setOf("after"))
        advanceTimeBy(150)
        runCurrent()
        assertNull(requireNotNull(next.await()).packages)
        assertFalse(requests.hasPending())
    }

    @Test fun fullRequestDuringAnActiveScanRemainsAFullTrailingScan() = runTest {
        val requests = FreezeReconcileRequests()
        requests.request(setOf("first"))
        val scanning = requireNotNull(requests.awaitBatch())
        requests.request(setOf("late"))
        requests.request()
        requests.request(setOf("last"))
        assertEquals(setOf("first"), scanning.packages)
        assertTrue(requests.hasPending())
        assertNull(requireNotNull(requests.awaitBatch()).packages)
        assertFalse(requests.hasPending())
    }

    @Test fun scopedReadIncludesPendingRetriesButNeverAcquiresUntrackedPackages() {
        val request = FreezeReconcileRequests.Request(setOf("changed", "not-tracked"))
        assertEquals(setOf("changed", "pending", "unverified"), request.targets(
            tracked = setOf("changed", "pending", "unverified", "unrelated-owner"),
            retry = setOf("pending", "unverified", "no-longer-tracked")))
    }

    @Test fun emptyScopeIsANoOpUnlessTrackedRulesNeedRetrying() = runTest {
        val requests = FreezeReconcileRequests()
        requests.request(emptySet())
        val request = requireNotNull(requests.awaitBatch())
        assertEquals(emptySet<String>(), request.packages)
        assertTrue(request.targets(setOf("verified"), emptySet()).isEmpty())
        assertEquals(setOf("pending"), request.targets(setOf("verified", "pending"), setOf("pending")))
        assertTrue(request.targets(emptySet(), setOf("removed-pending")).isEmpty())
    }

    @Test fun fullScanAlwaysIncludesEveryTrackedRule() {
        val tracked = setOf("verified", "pending", "unverified")
        assertEquals(tracked, FreezeReconcileRequests.Request(null).targets(tracked, emptySet()))
        assertEquals(tracked, FreezeReconcileRequests.Request(null).targets(tracked, setOf("untracked")))
    }
}
