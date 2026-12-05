package com.aistra.hail.app

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LauncherChangeSignalsTest {
    @Test fun unrelatedPackageDoesNotWakeTarget() = runTest {
        var ready = false
        launch { LauncherChangeSignals.await("example.target", 100); ready = true }
        runCurrent()
        LauncherChangeSignals.changed("example.other")
        runCurrent()
        assertFalse(ready)
        LauncherChangeSignals.changed("example.target")
        runCurrent()
        assertTrue(ready)
    }

    @Test fun missedBroadcastHasBoundedFallback() = runTest {
        var ready = false
        launch { LauncherChangeSignals.await("example.target", 100); ready = true }
        runCurrent()
        advanceTimeBy(99)
        runCurrent()
        assertFalse(ready)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(ready)
    }
}
