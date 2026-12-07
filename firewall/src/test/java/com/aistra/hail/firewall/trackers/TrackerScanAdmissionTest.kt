package com.aistra.hail.firewall.trackers

import org.junit.Assert.*
import org.junit.Test

class TrackerScanAdmissionTest {
    @Test fun nestedInteractiveRequestsPauseOnlyAutomaticAdmission() {
        val admission = TrackerScanAdmission()
        var wakes = 0
        assertTrue(admission.canStart(false))
        val outer = admission.pause { wakes++ }
        val inner = admission.pause { wakes++ }
        assertFalse(admission.canStart(false))
        assertTrue(admission.canStart(true))
        inner.close()
        assertFalse(admission.canStart(false))
        assertEquals(0, wakes)
        outer.close()
        assertTrue(admission.canStart(false))
        assertEquals(1, wakes)
        outer.close()
        inner.close()
        assertEquals(1, wakes)
    }

    @Test fun exceptionalInteractiveRequestDoesNotStrandTheScanQueue() {
        val admission = TrackerScanAdmission()
        var wakes = 0
        val pause = admission.pause { wakes++ }
        try {
            throw IllegalStateException("fixture")
        } catch (_: IllegalStateException) {
            assertFalse(admission.canStart(false))
        } finally { pause.close() }
        assertTrue(admission.canStart(false))
        assertEquals(1, wakes)
    }
}
