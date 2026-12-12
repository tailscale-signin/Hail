package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class PackageUidResolutionTest {
    @Test fun exactUserMustMatchAndMissingRepliesNeverProveAbsence() {
        assertEquals(PackageUidResolution.Installed(10123), PackageUidResolution.fromReply("10123", 0))
        assertEquals(PackageUidResolution.Installed(1010123), PackageUidResolution.fromReply("1010123", 10))
        for (reply in listOf(null, "", "-1", "1010123", "Error: binder died", "Error: permission denied", "garbage")) {
            assertEquals(PackageUidResolution.Unavailable, PackageUidResolution.fromReply(reply, 0))
        }
    }

    @Test fun onlyAffirmativeAbsentInstallationCanRetireSavedTarget() {
        assertEquals(PackageUidResolution.NotInstalled,
            PackageUidResolution.fromReply("Error: PACKAGE_NOT_INSTALLED [PACKAGE_NOT_INSTALLED]", 10))
        assertEquals(PackageUidResolution.Unavailable,
            PackageUidResolution.fromReply("Error: java.lang.IllegalStateException: Package is not installed for requested user", 0))
        assertEquals(PackageUidResolution.Unavailable,
            PackageUidResolution.fromReply("Error: UID lookup unavailable [PACKAGE_NOT_INSTALLED]", 0))
    }
}
