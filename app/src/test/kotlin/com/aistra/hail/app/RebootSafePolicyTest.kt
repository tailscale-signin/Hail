package com.aistra.hail.app

import org.junit.Assert.assertEquals
import org.junit.Test

class RebootSafePolicyTest {
    private fun route(frozen: Boolean = true, enabled: Boolean = true, managed: Boolean = true,
                      supported: Boolean = true, installed: Boolean = true, appEnabled: Boolean = true,
                      suspended: Boolean = false, tracked: Boolean = false, launchable: Boolean = true,
                      essential: Boolean = false) = RebootSafePolicy.route(frozen, enabled, managed, supported,
        installed, appEnabled, suspended, tracked, launchable, essential)

    @Test fun selectedLaunchableAppsUseSuspensionOnlyWhenOptedIn() {
        assertEquals(RebootSafePolicy.Route.SUSPEND, route())
        assertEquals(RebootSafePolicy.Route.ORIGINAL, route(enabled = false))
        assertEquals(RebootSafePolicy.Route.ORIGINAL, route(managed = false))
    }

    @Test fun unsupportedAndEssentialAppsAreNotHardDisabledByFallback() {
        assertEquals(RebootSafePolicy.Route.REFUSE, route(supported = false))
        assertEquals(RebootSafePolicy.Route.REFUSE, route(launchable = false))
        assertEquals(RebootSafePolicy.Route.REFUSE, route(essential = true))
    }

    @Test fun existingHardDisableAndMissingPackagesRetainOriginalRoute() {
        assertEquals(RebootSafePolicy.Route.ORIGINAL, route(appEnabled = false))
        assertEquals(RebootSafePolicy.Route.ORIGINAL, route(installed = false))
        assertEquals(RebootSafePolicy.Route.ORIGINAL, route(frozen = false, suspended = false))
    }

    @Test fun existingSuspensionRemainsRecoverableAfterTurningToggleOff() {
        assertEquals(RebootSafePolicy.Route.SUSPEND, route(frozen = false, enabled = false, suspended = true, tracked = true))
        assertEquals(RebootSafePolicy.Route.SUSPEND, route(enabled = false, suspended = true, tracked = true))
        assertEquals(RebootSafePolicy.Route.ORIGINAL, route(enabled = false, suspended = false, tracked = true))
    }
}
