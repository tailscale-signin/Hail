package com.aistra.hail.firewall.firewall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridFirewallPolicyTest {
    @Test fun nativeAccessOffersAssistanceForTransportScopesOnly() {
        for (scope in listOf(NetworkScope.WIFI, NetworkScope.MOBILE)) {
            assertEquals(HybridFirewallPolicy.Route.ASSISTED, HybridFirewallPolicy.route(scope, true))
            assertEquals(HybridFirewallPolicy.Route.UNSUPPORTED, HybridFirewallPolicy.route(scope, false))
        }
        for (scope in listOf(NetworkScope.LOCAL, NetworkScope.VPN)) {
            assertEquals(HybridFirewallPolicy.Route.UNSUPPORTED, HybridFirewallPolicy.route(scope, true))
        }
    }

    @Test fun activityDiscoveryRequiresExportAndPermission() {
        assertTrue(AsusFirewallBackend.accessible(true, true, true, null) { false })
        assertFalse(AsusFirewallBackend.accessible(false, true, true, null) { true })
        assertFalse(AsusFirewallBackend.accessible(true, false, true, null) { true })
        assertFalse(AsusFirewallBackend.accessible(true, true, false, null) { true })
        assertFalse(AsusFirewallBackend.accessible(true, true, true, "vendor.permission") { false })
        assertTrue(AsusFirewallBackend.accessible(true, true, true, "vendor.permission") { true })
    }

    @Test fun candidatePriorityDoesNotTreatGeneralActivitiesAsFirewall() {
        assertEquals(0, AsusFirewallBackend.screenPriority("vendor.FirewallActivity"))
        assertEquals(1, AsusFirewallBackend.screenPriority("vendor.DataUsageActivity"))
        assertEquals(3, AsusFirewallBackend.screenPriority("vendor.MainActivity"))
    }
    @Test fun firewallPermissionUsesActualServiceDeclaration() {
        assertEquals("com.asus.permission.MANAGE_FIREWALL",
            AsusFirewallBackend.firewallPermission(listOf(null, "com.asus.permission.MANAGE_FIREWALL")))
        assertEquals("com.asus.mobilemanager.permission.MANAGE_MGR_FIREWALL",
            AsusFirewallBackend.firewallPermission(listOf("com.asus.mobilemanager.permission.MANAGE_MGR_FIREWALL")))
        assertEquals(AsusFirewallBackend.PERMISSION, AsusFirewallBackend.firewallPermission(listOf("unrelated")))
    }
}

