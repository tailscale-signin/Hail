package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test

class RefreshRequestGateTest {
    @Test fun lifecycleBurstStartsOneWorkerAndOneTrailingRefresh() {
        val gate = RefreshRequestGate()
        assertTrue(gate.request())
        repeat(100) { assertFalse(gate.request()) }
        assertTrue(gate.complete())
        assertFalse(gate.complete())
        assertTrue(gate.request())
        assertFalse(gate.complete())
    }

    @Test fun binderReplacementDuringTrailingRefreshCannotBeLost() {
        val gate = RefreshRequestGate()
        assertTrue(gate.request())
        assertFalse(gate.request())
        assertTrue(gate.complete())
        assertFalse(gate.request())
        assertTrue(gate.complete())
        assertFalse(gate.complete())
    }
}
