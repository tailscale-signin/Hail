package com.aistra.hail.firewall.shizuku

import org.junit.Assert.*
import org.junit.Test

class SettledHelperHandoffTest {
    private val settled = HelperMigrationPolicy.SettledEvidence(790, 790, 405, 405, 0, false)

    @Test fun verifiedStaticOwnershipCanSurviveColdHandoff() {
        assertTrue(HelperMigrationPolicy.mayHandoffSettled(4710, false, settled))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4710, true, settled))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4607, false, settled))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(0, false, settled))
    }

    @Test fun unresolvedOwnershipOrUnknownBootIsNeverReplaceable() {
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4710, false, settled.copy(unsettledRows = 1)))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4710, false, settled.copy(namedRows = 404)))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4710, false, settled.copy(busy = true)))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4710, false, settled.copy(currentBoot = 791)))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4710, false, settled.copy(currentBoot = -1)))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4710, false, settled.copy(totalRows = 0, namedRows = 0)))
        assertFalse(HelperMigrationPolicy.mayHandoffSettled(4710, false, null))
    }
}
