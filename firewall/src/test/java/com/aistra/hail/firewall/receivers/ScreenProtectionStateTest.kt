package com.aistra.hail.firewall.receivers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenProtectionStateTest {
    @Test fun screenOffBlocksWithoutAConfiguredCredentialLock() {
        assertTrue(ScreenProtectionState.shouldBlock(false, false))
    }

    @Test fun wakingTheDisplayDoesNotBypassAnExistingLock() {
        assertTrue(ScreenProtectionState.shouldBlock(true, true))
        assertFalse(ScreenProtectionState.shouldBlock(true, false))
    }

    @Test fun missingPlatformStateDoesNotGrantNetworkAccess() {
        assertTrue(ScreenProtectionState.shouldBlock(null, false))
        assertTrue(ScreenProtectionState.shouldBlock(true, null))
    }
}
