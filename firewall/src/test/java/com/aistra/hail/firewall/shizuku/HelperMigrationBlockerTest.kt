package com.aistra.hail.firewall.shizuku

import org.junit.Assert.*
import org.junit.Test

class HelperMigrationBlockerTest {
    @Test fun activeRecoveryAndExposedHelpersRemainProtected() {
        val blockers = HelperMigrationPolicy.replacementBlockers(4710, true, true)
        assertEquals(setOf("ACTIVE_OWNERSHIP_OR_RECOVERY", "HELPER_ALREADY_EXPOSED"), blockers)
        assertFalse(HelperMigrationPolicy.mayReplace(4710, true, true))
        assertTrue(HelperMigrationPolicy.mayReplace(4710, false, false))
    }

    @Test fun unknownVersionCannotBeDestroyedByGuessing() {
        assertTrue("UNKNOWN_OR_CURRENT_PROTOCOL" in HelperMigrationPolicy.replacementBlockers(0, false, false))
        assertFalse(HelperMigrationPolicy.mayReplace(0, false, false))
    }
}
