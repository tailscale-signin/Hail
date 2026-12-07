package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundObservationTest {
    @Test fun noFocusedTaskIsNotBackendFailure() {
        assertEquals(ForegroundTaskProbe.Observation.NoFocusedTask,
            ForegroundTaskProbe.classify("Error (code 2): no uniquely focused visible task"))
        assertEquals(ForegroundTaskProbe.Observation.Unavailable,
            ForegroundTaskProbe.classify("Error (code 1): service unavailable"))
        assertEquals(ForegroundTaskProbe.Observation.Unavailable, ForegroundTaskProbe.classify(null))
        assertEquals(ForegroundTaskProbe.Observation.Unavailable, ForegroundTaskProbe.classify("0:unknown"))
    }
    @Test fun focusEvidenceRetainsUserIdentity() {
        assertEquals(ForegroundTaskProbe.Observation.Focused("10:com.example.app"),
            ForegroundTaskProbe.classify("10:com.example.app"))
        assertEquals(ForegroundTaskProbe.Observation.Focused("com.example.app"),
            ForegroundTaskProbe.classify("0:com.example.app"))
    }
}
