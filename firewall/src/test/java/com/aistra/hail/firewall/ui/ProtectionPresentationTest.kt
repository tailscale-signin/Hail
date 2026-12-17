package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.utils.ProtectionOwner
import com.aistra.hail.firewall.utils.ProtectionState
import com.aistra.hail.firewall.utils.ProtectionTarget
import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectionPresentationTest {
    @Test fun selectedOwnerIsNeverEnoughForRedShield() {
        assertEquals(ProtectionPresentation.Tone.ATTENTION, ProtectionPresentation.tone(
            ProtectionTarget("fixture", setOf(ProtectionOwner.MANUAL), ProtectionState.UNVERIFIED)))
        assertEquals(ProtectionPresentation.Tone.BLOCKED, ProtectionPresentation.tone(
            ProtectionTarget("fixture", setOf(ProtectionOwner.MANUAL), ProtectionState.VERIFIED_BLOCK)))
    }

    @Test fun pendingReleaseRemainsAmberAndTemporaryPolicyIsNeutral() {
        assertEquals(ProtectionPresentation.Tone.ATTENTION, ProtectionPresentation.tone(
            ProtectionTarget("fixture", state = ProtectionState.VERIFIED_BLOCK, pendingRelease = true)))
        assertEquals(ProtectionPresentation.Tone.NEUTRAL, ProtectionPresentation.tone(
            ProtectionTarget("fixture", state = ProtectionState.TEMPORARILY_ALLOWED)))
        assertEquals(ProtectionPresentation.Tone.NEUTRAL, ProtectionPresentation.tone(ProtectionTarget("fixture")))
    }
}
