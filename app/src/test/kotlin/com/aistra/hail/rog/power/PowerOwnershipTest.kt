package com.aistra.hail.rog.power

import org.junit.Assert.*
import org.junit.Test

class PowerOwnershipTest {
    private val lease = PowerLease("peak_refresh_rate", "120.0", "60.0", "firmware", 2000, 4)

    @Test fun restoreOnlyOurObservedValue() {
        assertEquals(ReleaseDecision.RESTORE, PowerOwnership.release(lease, "60.0"))
        assertEquals(ReleaseDecision.ALREADY_RESTORED, PowerOwnership.release(lease, "120.0"))
        assertEquals(ReleaseDecision.EXTERNAL_CHANGE, PowerOwnership.release(lease, "90.0"))
        assertEquals(ReleaseDecision.UNKNOWN, PowerOwnership.release(lease, null))
        // A system update or an ADB/root switch must not strand the display limit.
        assertEquals(ReleaseDecision.RESTORE,
            PowerOwnership.release(lease.copy(fingerprint = "earlier firmware", uid = 0), "60.0"))
    }

    @Test fun equivalentRefreshRatesAreNotExternalChanges() {
        assertEquals(ReleaseDecision.RESTORE, PowerOwnership.release(lease, "60"))
        assertEquals(ReleaseDecision.RESTORE, PowerOwnership.release(lease, "60.000004"))
        assertEquals(ReleaseDecision.EXTERNAL_CHANGE, PowerOwnership.release(lease, "60.5"))
        assertTrue(PowerOwnership.same(DisplayRateScript.ABSENT, DisplayRateScript.ABSENT))
        assertFalse(PowerOwnership.same(DisplayRateScript.ABSENT, "60.0"))
        assertFalse(PowerOwnership.same("NaN", "60.0"))
    }

    @Test fun chargingIsNeitherAFailureNorAManualChange() {
        fun step(owned: Boolean, on: Boolean, charging: Boolean, confirmed: Boolean = true) =
            PowerOwnership.saverStep(owned, on, charging, confirmed)
        assertEquals(SaverStep.REQUEST, step(owned = false, on = false, charging = false))
        assertEquals(SaverStep.HELD, step(owned = true, on = true, charging = false))
        assertEquals(SaverStep.ALREADY_ON, step(owned = false, on = true, charging = false))
        assertEquals(SaverStep.CHARGING, step(owned = true, on = false, charging = true))
        assertEquals(SaverStep.CHARGING, step(owned = false, on = false, charging = true))
        assertEquals(SaverStep.EXTERNAL_OFF, step(owned = true, on = false, charging = false))
        // Android never confirmed the request, so its absence says nothing about the user.
        assertEquals(SaverStep.REQUEST, step(owned = true, on = false, charging = false, confirmed = false))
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
