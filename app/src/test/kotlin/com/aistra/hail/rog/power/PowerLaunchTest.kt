package com.aistra.hail.rog.power

import org.junit.Assert.*
import org.junit.Test

class PowerLaunchTest {
    @Test fun blankSharedEventRequestsNewEvidenceWithoutCancellingOrRevivingFocus() {
        val focus = PowerFocusTracker()
        focus.update("com.example")
        val before = focus.snapshot()
        focus.invalidateProbe()
        assertFalse(focus.updateIfCurrent(before.revision, "com.old"))
        assertEquals(before.epoch, focus.snapshot().epoch)
        assertEquals(before.key, focus.snapshot().key)
        assertTrue(focus.updateIfCurrent(focus.snapshot().revision, null))
        assertNull(focus.snapshot().key)
    }

    @Test fun delayedExpiryCannotReviveAPauseOnReentry() {
        val now = 5_000_000L
        fun changed(until: Long, leaving: Boolean) = BatteryExemptionPolicy.onFocusChange(
            until, now, leaving = leaving, entering = !leaving)
        assertEquals(0L, changed(now - 1, false))
        assertEquals(0L, changed(now, false))
        assertEquals(now + 1, changed(now + 1, false))
        assertEquals(now + BatteryExemptionPolicy.DURATION, changed(now - 1, true))
        assertEquals(0L, changed(0L, true))
    }

    @Test fun launchHintOnlyAcceleratesProbesAndNeverGrantsFocus() {
        val schedule = PowerProbeSchedule()
        val focus = PowerFocusTracker()
        schedule.launch("com.example")
        repeat(3) { assertEquals(350L, schedule.nextDelay("com.launcher", false)) }
        assertEquals(5000L, schedule.nextDelay("com.launcher", false))
        assertNull(focus.snapshot().key)
        schedule.launch("com.example")
        assertEquals(5000L, schedule.nextDelay("com.example", false))
    }

    @Test fun checksRunMoreOftenOnlyWhileNoLiveEventCanAnnounceAnOpenedApp() {
        val schedule = PowerProbeSchedule()
        assertEquals(2_000L, schedule.nextDelay("com.launcher", false, 2_000L))
        repeat(2) { assertEquals(500L, schedule.nextDelay(null, true, 2_000L)) }
        assertEquals("A failing helper is not polled faster", 5_000L, schedule.nextDelay(null, true, 2_000L))
        assertEquals(5_000L, schedule.nextDelay("com.launcher", false))
    }

    @Test fun failedProbeKeepsFocusBrieflyButConfirmedDepartureReleasesImmediately() {
        val focus = PowerFocusTracker()
        focus.update("com.example")
        val current = focus.snapshot()
        assertFalse(focus.unavailable(current.revision))
        assertEquals(current, focus.snapshot())
        assertTrue(focus.updateIfCurrent(current.revision, null))
        assertNull(focus.snapshot().key)
    }

    @Test fun newEventSupersedesLateMissesAndSustainedLossReleasesFocus() {
        val focus = PowerFocusTracker()
        val schedule = PowerProbeSchedule()
        focus.update("com.example")
        val before = focus.snapshot()
        repeat(2) {
            assertFalse(focus.unavailable(before.revision))
            assertEquals(500L, schedule.nextDelay(null, true))
        }
        focus.update("com.next")
        assertFalse(focus.unavailable(before.revision))
        val after = focus.snapshot()
        assertEquals("com.next", after.key)
        repeat(2) { assertFalse(focus.unavailable(after.revision)) }
        assertTrue(focus.unavailable(after.revision))
        assertNull(focus.snapshot().key)
        assertEquals(5000L, schedule.nextDelay(null, true))
    }

    @Test fun aSuccessfulSameAppProbeResetsTheFailureBudget() {
        val focus = PowerFocusTracker()
        focus.update("com.example")
        val sample = focus.snapshot()
        repeat(2) { assertFalse(focus.unavailable(sample.revision)) }
        assertTrue(focus.updateIfCurrent(sample.revision, sample.key))
        assertFalse(focus.unavailable(sample.revision))
        assertEquals(sample, focus.snapshot())
    }
}
