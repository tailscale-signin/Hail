package com.aistra.hail.rog.power

import org.junit.Assert.*
import org.junit.Test

class PowerOwnershipTest {
    private val lease = PowerLease("peak_refresh_rate", "120.0", "60.0", "firmware", 2000, 4)

    @Test fun restoreOnlyOurObservedValueOnMatchingDevice() {
        assertEquals(ReleaseDecision.RESTORE, PowerOwnership.release(lease, "60.0", "firmware", 2000))
        assertEquals(ReleaseDecision.ALREADY_RESTORED, PowerOwnership.release(lease, "120.0", "firmware", 2000))
        assertEquals(ReleaseDecision.EXTERNAL_CHANGE, PowerOwnership.release(lease, "90.0", "firmware", 2000))
        assertEquals(ReleaseDecision.UNKNOWN, PowerOwnership.release(lease, null, "firmware", 2000))
        assertEquals(ReleaseDecision.WRONG_DEVICE, PowerOwnership.release(lease, "60.0", "new", 2000))
        assertEquals(ReleaseDecision.WRONG_DEVICE, PowerOwnership.release(lease, "60.0", "firmware", 0))
    }

    @Test fun retargetDoesNotReapplyOverAnExternalDisplayChoice() {
        fun preserve(observed: String?) =
            PowerOwnership.preserveOnRetarget(PowerOwnership.release(lease, observed, "firmware", 2000))
        assertTrue(preserve("90.0"))
        assertTrue(preserve(lease.original))
        assertFalse(preserve(lease.requested))
        assertFalse(preserve(null))
        assertFalse(PowerOwnership.preserveOnRetarget(ReleaseDecision.WRONG_DEVICE))
    }

    @Test fun foregroundAndExemptionControlDevicePolicy() {
        assertTrue(PowerOwnership.foregroundTarget(false, true, false, true))
        assertFalse(PowerOwnership.foregroundTarget(false, true, false, false))
        assertFalse(PowerOwnership.foregroundTarget(false, true, true, true))
        assertFalse(PowerOwnership.foregroundTarget(true, true, true, true))
        assertTrue(PowerOwnership.foregroundTarget(true, false, false, false))
    }

    @Test fun followsOnlyExternallyOwnedAndroidSaver() {
        assertTrue(PowerOwnership.followExternal(true, true, false))
        assertFalse(PowerOwnership.followExternal(true, true, true))
        assertFalse(PowerOwnership.followExternal(false, true, false))
        assertFalse(PowerOwnership.followExternal(true, false, false))
        assertFalse(PowerOwnership.followExternal(true, null, false))
    }

    @Test fun badgeRequiresAnEnabledUnpausedPolicy() {
        assertTrue(BatteryBadgePolicy.visible(true, false, false))
        assertFalse(BatteryBadgePolicy.visible(false, false, false))
        assertFalse(BatteryBadgePolicy.visible(true, true, false))
        assertFalse(BatteryBadgePolicy.visible(true, false, true))
    }

    @Test fun exemptionSurvivesForegroundAndExpiresAfterDeparture() {
        val now = 1_000_000L
        val end = BatteryExemptionPolicy.deadline(now)
        assertTrue(BatteryExemptionPolicy.active(end, end + 1, true))
        assertFalse(BatteryExemptionPolicy.active(end, end, false))
        assertEquals(end, BatteryExemptionPolicy.bounded(end + 500, now))
        assertFalse(BatteryExemptionPolicy.active(0, now, true))
    }
}
