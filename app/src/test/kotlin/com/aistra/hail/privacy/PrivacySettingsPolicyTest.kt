package com.aistra.hail.privacy

import org.junit.Assert.*
import org.junit.Test

class PrivacySettingsPolicyTest {
    @Test fun privateDnsUsesPublicNetworkSettingsWithVersionAndSystemFallbacks() {
        assertTrue(PrivacySettingsPolicy.actions(PrivacySettingsDestination.PRIVATE_DNS, 27, false).isEmpty())
        assertEquals(listOf("android.settings.WIRELESS_SETTINGS", "android.settings.SETTINGS"),
            PrivacySettingsPolicy.actions(PrivacySettingsDestination.PRIVATE_DNS, 28, false))
    }

    @Test fun workProfileReviewUsesPublicAccountSettingsWithoutHiddenUserManagement() {
        assertEquals(listOf("android.settings.SYNC_SETTINGS", "android.settings.SETTINGS"),
            PrivacySettingsPolicy.actions(PrivacySettingsDestination.WORK_PROFILE, 23, false))
    }

    @Test fun privateSpaceIsUnsupportedBeforeAndroid15AndNeverRequestsProvisioning() {
        assertTrue(PrivacySettingsPolicy.actions(PrivacySettingsDestination.PRIVATE_SPACE, 34, false).isEmpty())
        assertEquals(listOf("android.settings.SECURITY_SETTINGS", "android.settings.PRIVACY_SETTINGS",
            "android.settings.SETTINGS"),
            PrivacySettingsPolicy.actions(PrivacySettingsDestination.PRIVATE_SPACE, 35, false))
        for (destination in PrivacySettingsDestination.entries) {
            assertFalse(PrivacySettingsPolicy.actions(destination, 35, true).any {
                it.contains("PROVISION") || it.contains("REQUEST") || it.contains("GRANT")
            })
        }
    }

    @Test fun missingPackageUsesManageAppsAndEverySupportedScreenHasASettingsFallback() {
        assertFalse(PrivacySettingsPolicy.APP_DETAILS in
            PrivacySettingsPolicy.actions(PrivacySettingsDestination.APP_DETAILS, 23, false))
        assertEquals(PrivacySettingsPolicy.APP_DETAILS,
            PrivacySettingsPolicy.actions(PrivacySettingsDestination.APP_DETAILS, 23, true).first())
        for (destination in PrivacySettingsDestination.entries) {
            val actions = PrivacySettingsPolicy.actions(destination, 35, false)
            assertEquals(destination.name, "android.settings.SETTINGS", actions.last())
            assertEquals(destination.name, actions.size, actions.distinct().size)
        }
    }
}
