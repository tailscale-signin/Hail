package com.aistra.hail.firewall.trackers

import org.junit.Assert.*
import org.junit.Test

class TrackerObservationPolicyTest {
    @Test fun anOldWorkerCannotOverwriteANewerInstallationCheckpoint() {
        assertNull(TrackerObservationPolicy.decide("old-apk", "new-apk", "new-apk", 200, 100))
        assertNull(TrackerObservationPolicy.decide("uninstalled-apk", null, "previous", 200, 100))
        assertNull(TrackerObservationPolicy.decide("", "", null, 200, 100))
    }

    @Test fun sameVersionReinstallationIsIdentifiedByTheApkIdentity() {
        val decision = TrackerObservationPolicy.decide("version-1-new-install", "version-1-new-install",
            "version-1-old-install", 200, 100)
        assertEquals(true, decision?.newOrUpdated)
    }

    @Test fun anEventConsumedWhileOffIsNotReplayedAndCatalogChangesDoNotCountAsAppUpdates() {
        assertEquals(false, TrackerObservationPolicy.decide("same-apk", "same-apk", "same-apk", 200, 100)?.newOrUpdated)
    }

    @Test fun optingInDoesNotSelectAnExistingInventory() {
        assertEquals(false, TrackerObservationPolicy.decide("old-app", "old-app", null, 99, 100)?.newOrUpdated)
        assertEquals(false, TrackerObservationPolicy.decide("new-app", "new-app", null, 200, Long.MAX_VALUE)?.newOrUpdated)
    }

    @Test fun aProfileWithUnknownInstallTimeRequiresAnObservedChange() {
        assertEquals(false, TrackerObservationPolicy.decide("profile-app", "profile-app", null, 0, 100)?.newOrUpdated)
        assertEquals(true, TrackerObservationPolicy.decide("profile-new", "profile-new", "profile-old", 0, 100)?.newOrUpdated)
    }
}
