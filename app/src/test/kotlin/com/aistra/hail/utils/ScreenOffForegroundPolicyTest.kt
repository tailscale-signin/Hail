package com.aistra.hail.utils

import com.aistra.hail.utils.ScreenOffForegroundPolicy.Event
import com.aistra.hail.utils.ScreenOffForegroundPolicy.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenOffForegroundPolicyTest {
    private val off = 20_000_000L
    private fun event(kind: Kind, offset: Long, pkg: String? = null, activity: String? = "Main") =
        Event(off + offset, kind, pkg, activity)
    private fun resolve(vararg events: Event) =
        ScreenOffForegroundPolicy.resolve(events.toList(), off + 100, true)

    @Test fun protectsTheActualForegroundDespiteLaterEvents() {
        assertEquals(setOf("music"), resolve(
            event(Kind.RESUME, -10_000, "browser"),
            event(Kind.PAUSE, -5_000, "browser"),
            event(Kind.RESUME, -4_000, "music"),
            event(Kind.SCREEN_OFF, 0),
            event(Kind.PAUSE, 30, "music"),
            event(Kind.RESUME, 500, "systemui")
        ))
    }

    @Test fun doesNotExpireAnAppThatHasBeenForegroundForHours() {
        assertEquals(setOf("reader"), resolve(
            event(Kind.RESUME, -10_800_000, "reader"),
            event(Kind.SCREEN_OFF, 0)
        ))
    }

    @Test fun lockInducedPauseRetainsTheApp() {
        assertEquals(setOf("player"), resolve(
            event(Kind.RESUME, -5_000, "player"),
            event(Kind.PAUSE, -150, "player"),
            event(Kind.STOP, -100, "player"),
            event(Kind.LOCK_SHOWN, -80),
            event(Kind.SCREEN_OFF, 0)
        ))
    }

    @Test fun switchingToLauncherBeforeLockDoesNotProtectPriorApp() {
        assertEquals(setOf("launcher"), resolve(
            event(Kind.RESUME, -8_000, "player"),
            event(Kind.PAUSE, -500, "player"),
            event(Kind.RESUME, -400, "launcher"),
            event(Kind.SCREEN_OFF, 0)
        ))
    }

    @Test fun multipleResumedPackagesAreProtected() {
        assertEquals(setOf("left", "right"), resolve(
            event(Kind.RESUME, -8_000, "left"),
            event(Kind.RESUME, -6_000, "right"),
            event(Kind.SCREEN_OFF, 0)
        ))
    }

    @Test fun pausingOneActivityDoesNotRemoveAnotherActivityOfSamePackage() {
        assertEquals(setOf("reader"), resolve(
            event(Kind.RESUME, -8_000, "reader", "A"),
            event(Kind.RESUME, -6_000, "reader", "B"),
            event(Kind.PAUSE, -4_000, "reader", "A"),
            event(Kind.SCREEN_OFF, 0)
        ))
    }

    @Test fun wakingAndRelockingInvalidatesTheOldWorker() {
        assertNull(resolve(
            event(Kind.RESUME, -2_000, "first"),
            event(Kind.SCREEN_OFF, 0),
            event(Kind.SCREEN_ON, 1_000),
            event(Kind.RESUME, 1_200, "second"),
            event(Kind.SCREEN_OFF, 2_000)
        ))
        assertEquals(setOf("second"), ScreenOffForegroundPolicy.resolve(listOf(
            event(Kind.RESUME, -2_000, "first"),
            event(Kind.SCREEN_OFF, 0),
            event(Kind.SCREEN_ON, 1_000),
            event(Kind.RESUME, 1_200, "second"),
            event(Kind.SCREEN_OFF, 2_000)
        ), off + 2_100, true))
    }

    @Test fun missingOrStaleHistoryFailsClosed() {
        assertNull(resolve(event(Kind.RESUME, -5_000, "reader")))
        assertNull(resolve(event(Kind.SCREEN_OFF, 0)))
        assertNull(resolve(
            event(Kind.RESUME, -10_000, "reader"),
            event(Kind.PAUSE, -5_000, "reader"),
            event(Kind.SCREEN_OFF, 0)
        ))
        assertNull(resolve(
            event(Kind.RESUME, -10_000, "reader"),
            event(Kind.RESET, -2_000),
            event(Kind.SCREEN_OFF, 0)
        ))
    }

    @Test fun alreadyLockedWithNoVisibleActivityHasNoForegroundExemption() {
        assertEquals(emptySet<String>(), resolve(
            event(Kind.RESUME, -12_000, "reader"),
            event(Kind.LOCK_SHOWN, -6_000),
            event(Kind.SCREEN_OFF, 0)
        ))
    }

    @Test fun ambiguousKeyguardTransitionDoesNotGuess() {
        assertNull(resolve(
            event(Kind.RESUME, -8_000, "reader"),
            event(Kind.LOCK_SHOWN, -500),
            event(Kind.RESUME, -100, "systemui"),
            event(Kind.SCREEN_OFF, 0)
        ))
    }

    @Test fun legacyAndroidUsesTheReceiverTimestamp() {
        assertEquals(setOf("reader"), ScreenOffForegroundPolicy.resolve(listOf(
            event(Kind.RESUME, -10_000, "reader"),
            event(Kind.PAUSE, 200, "reader"),
            event(Kind.RESUME, 400, "later")
        ), off, false))
    }

    @Test fun elapsedClockRejectsRebootClockChangesAndOldJobs() {
        assertTrue(ScreenOffForegroundPolicy.isCurrentClock(off, 1_000, off + 20_000, 21_000))
        assertFalse(ScreenOffForegroundPolicy.isCurrentClock(off, 1_000, off + 20_000, 500))
        assertFalse(ScreenOffForegroundPolicy.isCurrentClock(off, 1_000, off + 20_000, 2_000))
        assertFalse(ScreenOffForegroundPolicy.isCurrentClock(off, 1_000, off + 90_000_000, 90_001_000))
        assertFalse(ScreenOffForegroundPolicy.isCurrentClock(-1, -1, off, 1_000))
    }
}
