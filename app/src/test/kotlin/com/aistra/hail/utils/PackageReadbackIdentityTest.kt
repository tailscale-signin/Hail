package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test

class PackageReadbackIdentityTest {
    @Test fun installedOnlyQueriesUseExactIdentityWithoutDependingOnOemMetadataFlags() {
        assertTrue(PackageReadbackIdentity.matches("app", "app", 10042, 0))
        assertTrue(PackageReadbackIdentity.matches("app", "app", 110042, 1))
    }

    @Test fun missingWrongPackageWrongUserAndInvalidIdentityAreNotInstalledEvidence() {
        assertFalse(PackageReadbackIdentity.matches("app", null, null, 0))
        assertFalse(PackageReadbackIdentity.matches("app", "other", 10042, 0))
        assertFalse(PackageReadbackIdentity.matches("app", "app", 110042, 0))
        assertFalse(PackageReadbackIdentity.matches("app", "app", 10042, 1))
        assertFalse(PackageReadbackIdentity.matches("app", "app", -1, 0))
        assertFalse(PackageReadbackIdentity.matches("app", "app", 10042, -1))
    }
}
