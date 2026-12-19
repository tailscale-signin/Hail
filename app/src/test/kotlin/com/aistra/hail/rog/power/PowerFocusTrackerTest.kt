package com.aistra.hail.rog.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerFocusTrackerTest {
    @Test fun lateProbeCannotReplaceNewerForegroundEvent() {
        val tracker = PowerFocusTracker()
        tracker.update("0:example.first")
        val revision = tracker.snapshot().revision
        tracker.update(null)
        assertFalse(tracker.updateIfCurrent(revision, "0:example.first"))
        assertEquals(null, tracker.snapshot().key)
    }

    @Test fun returningToSameAppStartsNewSessionEvenWhenEventsConflate() {
        val tracker = PowerFocusTracker()
        tracker.update("0:example.first")
        val epoch = tracker.snapshot().epoch
        tracker.update(null)
        tracker.update("0:example.first")
        assertTrue(tracker.snapshot().epoch > epoch)
    }

    @Test fun repeatedEventsInvalidateProbeWithoutChangingSession() {
        val tracker = PowerFocusTracker()
        tracker.update("0:example.first")
        val before = tracker.snapshot()
        tracker.update("0:example.first")
        assertEquals(before.epoch, tracker.snapshot().epoch)
        assertFalse(tracker.updateIfCurrent(before.revision, null))
        assertTrue(tracker.updateIfCurrent(tracker.snapshot().revision, null))
    }
}
