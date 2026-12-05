package com.aistra.hail.firewall.shizuku

import org.junit.Assert.*
import org.junit.Test

class HelperMigrationPolicyTest {
    @Test fun onlyKnownIdleLegacyVersionIsReplaceable() {
        assertTrue(HelperMigrationPolicy.mayReplace(4607, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4708, false, false))
        for (version in listOf(-1, 0, 1, 4606, 4709, 4800)) {
            assertFalse(HelperMigrationPolicy.mayReplace(version, false, false))
        }
    }

    @Test fun anyRecoveryOrPriorExposurePreventsReplacement() {
        assertFalse(HelperMigrationPolicy.mayReplace(4607, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4607, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4607, true, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4708, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4708, false, true))
    }
}
