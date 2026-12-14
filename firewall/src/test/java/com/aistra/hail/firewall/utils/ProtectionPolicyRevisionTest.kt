package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class ProtectionPolicyRevisionTest {
    private fun revision(selected: Boolean = true, mode: Int = 0, metered: Boolean = false,
        owners: Set<ProtectionOwner> = setOf(ProtectionOwner.MANUAL), automatic: Long = 1,
        pause: String? = null) = ProtectionPolicyRevision.of("com.example.app", selected, true, "HYBRID", mode,
        metered, "SHIZUKU", false, owners, automatic, pause)

    @Test fun evidenceRefreshAndUnrelatedTargetsCannotChangeTargetRevision() {
        val original = revision()
        assertEquals(original, revision())
        assertEquals(64, original.length)
    }

    @Test fun ownSelectionModeScopeAndOwnersInvalidateOldUndo() {
        val original = revision()
        assertNotEquals(original, revision(selected = false))
        assertNotEquals(original, revision(mode = 1))
        assertNotEquals(original, revision(metered = true))
        assertNotEquals(original, revision(owners = setOf(ProtectionOwner.MANUAL, ProtectionOwner.AUTOMATIC)))
        assertNotEquals(original, revision(pause = "specific-pause"))
        assertNotEquals(original, revision(automatic = 2))
    }

    @Test fun setIterationOrderIsNotAPolicyChange() {
        assertEquals(revision(owners = linkedSetOf(ProtectionOwner.MANUAL, ProtectionOwner.LOCKDOWN)),
            revision(owners = linkedSetOf(ProtectionOwner.LOCKDOWN, ProtectionOwner.MANUAL)))
    }
}
