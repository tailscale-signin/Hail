package com.aistra.hail.privacy

import org.junit.Assert.*
import org.junit.Test

class PrivacyAuditClassifierTest {
    @Test fun declaredUsageAccessNeverBecomesAnAssumedGrant() {
        val capabilities = PrivacyAuditClassifier.capabilities(
            setOf(PrivacyAuditClassifier.PACKAGE_USAGE_STATS), emptySet())
        assertEquals(setOf(PrivacyCapability.USAGE_ACCESS), capabilities)
        assertEquals(PrivacyAccessState.DECLARED_UNKNOWN,
            PrivacyAuditClassifier.usageAccess(PrivacyCapability.USAGE_ACCESS in capabilities))
        assertEquals(PrivacyAccessState.NOT_DECLARED, PrivacyAuditClassifier.usageAccess(false))
    }

    @Test fun normalNetworkAndInstallPermissionsAreNotClassifiedAsSurveillance() {
        assertTrue(PrivacyAuditClassifier.capabilities(setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.REQUEST_INSTALL_PACKAGES"
        ), emptySet()).isEmpty())
    }

    @Test fun serviceCapabilitiesComeFromServiceDeclarationsNotUsesPermissionNames() {
        val permissions = setOf(PrivacyAuditClassifier.BIND_ACCESSIBILITY_SERVICE,
            PrivacyAuditClassifier.BIND_NOTIFICATION_LISTENER_SERVICE)
        assertTrue(PrivacyAuditClassifier.capabilities(permissions, emptySet()).isEmpty())
        assertEquals(setOf(PrivacyCapability.ACCESSIBILITY_SERVICE, PrivacyCapability.NOTIFICATION_LISTENER),
            PrivacyAuditClassifier.capabilities(emptySet(), permissions))
    }

    @Test fun unavailableServiceEvidenceNeverClaimsTheServiceIsDisabled() {
        assertEquals(PrivacyAccessState.UNKNOWN, PrivacyAuditClassifier.serviceAccess(true, null))
        assertEquals(PrivacyAccessState.NOT_ENABLED, PrivacyAuditClassifier.serviceAccess(true, false))
        assertEquals(PrivacyAccessState.ENABLED, PrivacyAuditClassifier.serviceAccess(true, true))
        // Public enabled-service evidence can outlive a partial package metadata read.
        assertEquals(PrivacyAccessState.ENABLED, PrivacyAuditClassifier.serviceAccess(false, true))
        assertEquals(PrivacyAccessState.NOT_DECLARED, PrivacyAuditClassifier.serviceAccess(false, null))
    }

    @Test fun inventoryCrossProfileAndLegacyTasksRemainDistinctDeclaredCapabilities() {
        assertEquals(setOf(PrivacyCapability.APP_INVENTORY, PrivacyCapability.CROSS_PROFILE_ACCESS,
            PrivacyCapability.RUNNING_APP_OBSERVATION), PrivacyAuditClassifier.capabilities(setOf(
            PrivacyAuditClassifier.QUERY_ALL_PACKAGES,
            "android.permission.INTERACT_ACROSS_USERS_FULL",
            "android.permission.INTERACT_ACROSS_PROFILES",
            "android.permission.GET_TASKS"
        ), emptySet()))
    }
}
