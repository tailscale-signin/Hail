package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FirewallEvidencePresentationTest {
    @Test fun priorOrUnknownBootCannotAdvertiseVerifiedTargets() {
        assertEquals(setOf("a"), FirewallEvidencePresentation.currentBootKeys(4, 4, setOf("a")))
        assertTrue(FirewallEvidencePresentation.currentBootKeys(5, 4, setOf("a")).isEmpty())
        assertTrue(FirewallEvidencePresentation.currentBootKeys(-1, -1, setOf("a")).isEmpty())
    }

    @Test fun acceptedOnOrNewBootShowsRecoveryUntilTheControlCompletes() {
        val saved = FirewallProtectionState.PROTECTED
        assertEquals(FirewallProtectionState.RECOVERING, FirewallEvidencePresentation.status(true, 4, 4, true, saved))
        assertEquals(FirewallProtectionState.RECOVERING, FirewallEvidencePresentation.status(true, 5, 4, false, saved))
        assertEquals(saved, FirewallEvidencePresentation.status(true, 4, 4, false, saved))
        assertEquals(FirewallProtectionState.DISABLED, FirewallEvidencePresentation.status(false, 5, 4, false,
            FirewallProtectionState.DISABLED))
    }
}
