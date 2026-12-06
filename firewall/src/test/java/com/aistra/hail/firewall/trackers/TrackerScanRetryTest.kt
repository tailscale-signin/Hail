package com.aistra.hail.firewall.trackers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TrackerScanRetryTest {
    private val stale = TrackerScanner.ScanResult.Success(emptyList(), versionCode = 1, installationStamp = "old")
    private val current = TrackerScanner.ScanResult.Success(emptyList(), versionCode = 2, installationStamp = "new")

    @Test fun `late package replacement retries current installation instead of exposing stale success`() = runBlocking {
        var calls = 0
        val pauses = mutableListOf<Long>()
        val result = TrackerScanRetry.currentInstallation(pause = { pauses.add(it) }) {
            if (calls++ == 0) TrackerScanAttempt(stale, superseded = true) else TrackerScanAttempt(current)
        }
        assertSame(current, result)
        assertEquals(2, calls)
        assertEquals(listOf(50L), pauses)
    }

    @Test fun `added and replaced broadcasts can each supersede an attempt`() = runBlocking {
        var calls = 0
        val result = TrackerScanRetry.currentInstallation(pause = {}) {
            calls++
            if (calls < 3) TrackerScanAttempt(TrackerScanner.ScanResult.Failed, superseded = true)
            else TrackerScanAttempt(current)
        }
        assertSame(current, result)
        assertEquals(3, calls)
    }

    @Test fun `invalidation storm is bounded and never returns obsolete results`() = runBlocking {
        var calls = 0
        val pauses = mutableListOf<Long>()
        val result = TrackerScanRetry.currentInstallation(pause = { pauses.add(it) }) {
            calls++
            TrackerScanAttempt(stale, superseded = true)
        }
        assertSame(TrackerScanner.ScanResult.Failed, result)
        assertEquals(TrackerScanRetry.MAX_ATTEMPTS, calls)
        assertEquals(listOf(50L, 100L), pauses)
    }

    @Test fun `unreadable or missing APK failure is not retried or rewritten`() = runBlocking {
        var calls = 0
        val result = TrackerScanRetry.currentInstallation(pause = { fail("A real failure must not retry") }) {
            calls++
            TrackerScanAttempt(TrackerScanner.ScanResult.Failed)
        }
        assertSame(TrackerScanner.ScanResult.Failed, result)
        assertEquals(1, calls)
    }

    @Test fun `partial result stays partial without retries`() = runBlocking {
        var calls = 0
        val partial = current.copy(complete = false)
        val result = TrackerScanRetry.currentInstallation(pause = { fail("An honest partial scan must not retry") }) {
            calls++
            TrackerScanAttempt(partial)
        }
        assertSame(partial, result)
        assertEquals(1, calls)
    }

    @Test fun `caller cancellation propagates during backoff`() = runBlocking {
        var calls = 0
        try {
            TrackerScanRetry.currentInstallation(pause = { throw CancellationException("cancelled") }) {
                calls++
                TrackerScanAttempt(stale, superseded = true)
            }
            fail("Cancellation must not become a scan failure")
        } catch (_: CancellationException) {
            assertEquals(1, calls)
        }
    }
}
