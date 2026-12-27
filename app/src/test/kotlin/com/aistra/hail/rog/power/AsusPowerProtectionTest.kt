package com.aistra.hail.rog.power

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsusPowerProtectionTest {
    @Test fun protectsOnlyMobileManagerOnAsus() {
        assertTrue(AsusPowerProtection.protected("com.asus.mobilemanager", true))
        assertFalse(AsusPowerProtection.protected("com.asus.mobilemanager", false))
        assertFalse(AsusPowerProtection.protected("com.asus.gamecenter", true))
        assertFalse(AsusPowerProtection.protected("com.asus.mobilemanager.other", true))
    }

    @Test fun cannotProceedWithAnExternallyRestrictedDependency() {
        assertTrue(AsusPowerProtection.available(true, false, false))
        assertFalse(AsusPowerProtection.available(false, false, false))
        assertFalse(AsusPowerProtection.available(true, true, false))
        assertFalse(AsusPowerProtection.available(true, false, true))
    }
}
