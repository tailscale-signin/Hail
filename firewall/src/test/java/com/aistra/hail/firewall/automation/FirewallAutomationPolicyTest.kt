package com.aistra.hail.firewall.automation

import org.junit.Assert.*
import org.junit.Test

class FirewallAutomationPolicyTest {
    private val key = "ab".repeat(32)

    @Test fun requiresExplicitOptInAndExactPerInstallKey() {
        assertFalse(FirewallAutomationPolicy.authorizes(false, key, key))
        assertFalse(FirewallAutomationPolicy.authorizes(true, null, key))
        assertFalse(FirewallAutomationPolicy.authorizes(true, key, null))
        assertFalse(FirewallAutomationPolicy.authorizes(true, key, "cd".repeat(32)))
        assertFalse(FirewallAutomationPolicy.authorizes(true, key, "$key\n"))
        assertTrue(FirewallAutomationPolicy.authorizes(true, key, key))
    }

    @Test fun malformedOrMissingStateNeverDefaultsToDisable() {
        assertNull(FirewallAutomationPolicy.parse("CONTROL", emptyMap()))
        assertNull(FirewallAutomationPolicy.parse("CONTROL", mapOf("state" to "false")))
        assertNull(FirewallAutomationPolicy.parse("CONTROL", mapOf("state" to false, "apps" to "")))
        assertEquals(FirewallAutomationPolicy.Request.Control(false, null), FirewallAutomationPolicy.parse("CONTROL", mapOf("state" to false)))
    }

    @Test fun normalizesValidProfileKeysAndRejectsShellOrUidOverflowInput() {
        assertEquals(listOf("com.example.app", "150:com.example.app"), FirewallAutomationPolicy.parseApps("0:com.example.app,150:com.example.app,com.example.app"))
        for (bad in listOf("com.example;reboot", "com.example.app,", "-1:com.example.app", "21474:com.example.app", "1:2:com.example.app", "com.example.app\nreboot")) {
            assertNull(bad, FirewallAutomationPolicy.parseApps(bad))
        }
        assertNull(FirewallAutomationPolicy.parseApps(List(FirewallAutomationPolicy.MAX_APPS + 1) { "com.example.app" }.joinToString(",")))
    }

    @Test fun profileAndInstallCommandsAreStrictlyTyped() {
        assertNull(FirewallAutomationPolicy.parse("PROFILE", emptyMap()))
        assertNull(FirewallAutomationPolicy.parse("PROFILE", mapOf("profile" to "Work", "force_enable" to "true")))
        assertEquals(FirewallAutomationPolicy.Request.Profile(null, "Work", true), FirewallAutomationPolicy.parse("PROFILE", mapOf("profile" to "Work", "force_enable" to true)))
        assertNull(FirewallAutomationPolicy.parse("APP_INSTALLED", mapOf("apps" to 1)))
        assertNull(FirewallAutomationPolicy.parse("SHELL", mapOf("command" to "reboot")))
    }
}
