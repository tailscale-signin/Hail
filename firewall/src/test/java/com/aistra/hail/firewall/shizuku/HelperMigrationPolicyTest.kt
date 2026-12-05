package com.aistra.hail.firewall.shizuku

import org.junit.Assert.*
import org.junit.Test

class HelperMigrationPolicyTest {
    @Test fun onlyKnownIdleLegacyVersionIsReplaceable() {
        assertTrue(HelperMigrationPolicy.mayReplace(4607, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4708, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4709, false, false))
        for (version in listOf(-1, 0, 1, 4606, 4710, 4800)) {
            assertFalse(HelperMigrationPolicy.mayReplace(version, false, false))
        }
    }

    @Test fun anyRecoveryOrPriorExposurePreventsReplacement() {
        assertFalse(HelperMigrationPolicy.mayReplace(4607, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4607, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4607, true, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4708, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4708, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4709, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4709, false, true))
    }

    @Test fun capabilitiesAreNegotiatedSeparatelyFromBatchSupport() {
        assertTrue(HelperMigrationPolicy.supportsUidBatches(4709))
        assertFalse(HelperMigrationPolicy.supportsDiagnostics(4709))
        assertTrue(HelperMigrationPolicy.supportsUidBatches(4710))
        assertTrue(HelperMigrationPolicy.supportsDiagnostics(4710))
        for (version in listOf(null, 0, 4607, 4708, 4800)) {
            assertFalse(HelperMigrationPolicy.supportsUidBatches(version))
            assertFalse(HelperMigrationPolicy.supportsDiagnostics(version))
        }
    }
}
