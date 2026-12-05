package com.aistra.hail.utils

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RefreshSignalsTest {
    @Test fun actionCompletionBypassesAndConsumesThePendingBroadcastDelay() = runTest {
        val signals = RefreshSignals()
        var notifications = 0
        backgroundScope.launch { signals.changes.collect { notifications++ } }
        runCurrent()
        repeat(100) {
            signals.request(coalesce = true)
            runCurrent()
            advanceTimeBy(1)
        }
        assertEquals(0, notifications)
        signals.request()
        runCurrent()
        assertEquals(1, notifications)
        advanceTimeBy(150)
        runCurrent()
        assertEquals(1, notifications)
    }

    @Test fun broadcastAfterActionCompletionStillGetsATrailingNotification() = runTest {
        val signals = RefreshSignals()
        var notifications = 0
        backgroundScope.launch { signals.changes.collect { notifications++ } }
        runCurrent()
        signals.request()
        runCurrent()
        assertEquals(1, notifications)
        signals.request(coalesce = true)
        runCurrent()
        advanceTimeBy(150)
        runCurrent()
        assertEquals(2, notifications)
    }

    @Test fun independentVisibleConsumersEachReceiveOneNotificationPerBurst() = runTest {
        val signals = RefreshSignals()
        var home = 0
        var apps = 0
        backgroundScope.launch { signals.changes.collect { home++ } }
        backgroundScope.launch { signals.changes.collect { apps++ } }
        runCurrent()
        repeat(350) {
            signals.request(coalesce = true)
            runCurrent()
            advanceTimeBy(1)
        }
        advanceTimeBy(150)
        runCurrent()
        assertEquals(1, home)
        assertEquals(1, apps)
    }
}
