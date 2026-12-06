package com.aistra.hail.firewall.privacy

import org.junit.Assert.*
import org.junit.Test

class PrivacyEnforcementPolicyTest {
    @Test fun strictLaunchRequiresFreshRequiredProtection() {
        assertFalse(PrivacyEnforcementPolicy.mayLaunch(true, false, true))
        assertTrue(PrivacyEnforcementPolicy.mayLaunch(true, true, true))
        assertTrue(PrivacyEnforcementPolicy.mayLaunch(false, false, true))
        assertTrue(PrivacyEnforcementPolicy.mayLaunch(true, false, false))
    }
    @Test fun evidenceCannotSurviveExpiryFutureClockOrGenerationChanges() {
        assertTrue(PrivacyEnforcementPolicy.evidenceCurrent(100, 100, true))
        assertFalse(PrivacyEnforcementPolicy.evidenceCurrent(100, 30_101, true))
        assertFalse(PrivacyEnforcementPolicy.evidenceCurrent(101, 100, true))
        assertFalse(PrivacyEnforcementPolicy.evidenceCurrent(100, 101, false))
    }
    @Test fun releasingOneOwnerPreservesSharedUidClaims() {
        val aliases = setOf("app.one", "app.two")
        assertFalse(PrivacyEnforcementPolicy.mayRelease(aliases, setOf("app.two"), emptySet(), emptySet()))
        assertFalse(PrivacyEnforcementPolicy.mayRelease(aliases, emptySet(), setOf("app.two"), emptySet()))
        assertFalse(PrivacyEnforcementPolicy.mayRelease(aliases, emptySet(), emptySet(), setOf("app.one")))
        assertTrue(PrivacyEnforcementPolicy.mayRelease(aliases, emptySet(), emptySet(), emptySet()))
        assertFalse(PrivacyEnforcementPolicy.mayRelease(emptySet(), emptySet(), emptySet(), emptySet()))
    }
    @Test fun pendingAndUnavailableProtectionNeverLooksVerified() {
        assertEquals(ProtectionStatus.UNAVAILABLE, PrivacyEnforcementPolicy.resultStatus(2, 0, 0, false))
        assertEquals(ProtectionStatus.PARTIAL, PrivacyEnforcementPolicy.resultStatus(2, 2, 1, true))
        assertEquals(ProtectionStatus.PARTIAL, PrivacyEnforcementPolicy.resultStatus(2, 1, 0, true))
        assertEquals(ProtectionStatus.VERIFIED, PrivacyEnforcementPolicy.resultStatus(2, 2, 0, true))
        assertEquals(ProtectionStatus.INACTIVE, PrivacyEnforcementPolicy.resultStatus(0, 0, 0, true))
    }
}
