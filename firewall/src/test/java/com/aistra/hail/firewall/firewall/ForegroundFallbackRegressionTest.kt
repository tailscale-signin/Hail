package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundFallbackRegressionTest {
    @Test fun failedWatcherDoesNotRestartOnEveryCallback() {
        assertTrue(ForegroundMonitorPolicy.watchRestartDue(-1, 100))
        assertFalse(ForegroundMonitorPolicy.watchRestartDue(100, 101))
        assertFalse(ForegroundMonitorPolicy.watchRestartDue(100, 15_099))
        assertTrue(ForegroundMonitorPolicy.watchRestartDue(100, 15_100))
        assertTrue(ForegroundMonitorPolicy.watchRestartDue(100, 0))
    }

    @Test fun fallbackDetectsTaskChangesWithoutWaitingForWatcherRetry() {
        assertTrue(ForegroundMonitorPolicy.taskProbeDue(false, -1, 100))
        assertFalse(ForegroundMonitorPolicy.taskProbeDue(false, 100, 1_099))
        assertTrue(ForegroundMonitorPolicy.taskProbeDue(false, 100, 1_100))
        assertFalse(ForegroundMonitorPolicy.taskProbeDue(true, 100, 1_100))
        assertTrue(ForegroundMonitorPolicy.taskProbeDue(true, 100, 5_100))
    }
}
