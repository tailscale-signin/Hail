package com.aistra.hail.firewall.backup

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class FirewallBackupPolicyTest {
    @Test fun rejectsTypeConfusionBeforePreferencesAreWritten() {
        rejects { FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "working_mode", "boolean", true) }
        rejects { FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "selected_apps", "string", "com.example.app") }
        rejects { FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "show_system_apps", "string", "true") }
        rejects { FirewallBackupPolicy.shouldImport("hail_firewall_adb", "port", "string", "5555") }
        rejects { FirewallBackupPolicy.shouldImport("hail_firewall_ui", "tour_shown", "int", 1) }
    }

    @Test fun rejectsValuesThatDoNotMatchTheirDeclaredKnownType() {
        rejects { FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "working_mode", "string", true) }
        rejects { FirewallBackupPolicy.shouldImport("hail_firewall_adb", "port", "int", Int.MAX_VALUE.toLong() + 1) }
        rejects { FirewallBackupPolicy.shouldImport("hail_firewall_adb", "port", "int", 1.5) }
        rejects { FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "selected_apps", "string_set", JSONArray().put("com.example.app").put(7)) }
    }

    @Test fun ignoresSecretsRecoveryStateUnknownStoresAndUnknownLegacyKeys() {
        for (key in listOf("firewall_enabled", "active_packages", "firewall_saved_elapsed", "firewall_update_ts",
            "smart_foreground_app", "firewall_temporary_packages", "shizuku_server_id", "app_lock_enabled",
            "app_lock_pin", "app_lock_biometric", "app_lock_pin_length", "access_key", "daemon_token",
            "future_unknown_key", "apps_cache_json_v1", "secondary_user_apps_cache")) {
            assertFalse(key, FirewallBackupPolicy.shouldImport("HailFirewallPrefs", key, "string", "ignored"))
        }
        assertFalse(FirewallBackupPolicy.shouldImport("hail_firewall_adb", "is_paired", "boolean", true))
        assertFalse(FirewallBackupPolicy.shouldImport("hail_firewall_ownership", "journal", "string", "ignored"))
        assertFalse(FirewallBackupPolicy.shouldImport("com.aistra.hail_preferences", "working_mode", "string", "ROOT"))
        assertFalse(FirewallBackupPolicy.shouldImport("../HailFirewallPrefs", "working_mode", "string", "ROOT"))
    }

    @Test fun preservesKnownUpstreamSettingsAndBoundedWidgetKeys() {
        assertTrue(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "working_mode", "string", "SHIZUKU"))
        assertTrue(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "profiles_json", "string", "[]"))
        assertTrue(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "selected_apps", "string_set", JSONArray().put("150:com.example.app")))
        assertTrue(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "floating_button_size", "int", 56))
        assertTrue(FirewallBackupPolicy.shouldImport("hail_firewall_ui", "onboarding_complete", "boolean", true))
        assertTrue(FirewallBackupPolicy.shouldImport("hail_firewall_adb", "port", "int", 5555))
        assertTrue(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "profile_widget_12", "string", "profile-id"))
        rejects { FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "widget_theme_12", "boolean", true) }
        assertNull(FirewallBackupPolicy.expectedType("HailFirewallPrefs", "profile_widget_2147483648"))
        assertNull(FirewallBackupPolicy.expectedType("HailFirewallPrefs", "profile_widget_../1"))
    }

    @Test fun privacyPreferencesArePortableButLaunchEvidenceAndHistoryAreNot() {
        for (key in listOf("privacy_firewall_launch_toast", "privacy_launch_guard", "privacy_strict_launch",
            "privacy_hide_notification_details", "freeze_firewall_automatic_enabled")) {
            assertTrue(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", key, "boolean", false))
            rejects { FirewallBackupPolicy.shouldImport("HailFirewallPrefs", key, "string", "false") }
        }
        for (key in listOf("privacy_last_launched_package", "privacy_launch_time", "privacy_usage_history",
            "manual_firewall_verified_v2", "freeze_firewall_verified_keys", "privacy_lockdown_network_v3",
            "privacy_lockdown_releasing_v3", "privacy_lockdown_uids_v3",
            "freeze_firewall_automatic_revision", "freeze_firewall_automatic_releases")) {
            assertFalse(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", key, "string", "ignored"))
        }
    }

    @Test fun retiredBackendSettingsCannotBeRestored() {
        for (key in listOf("skip_vpn_info", "privacy_restore_vpn_after_boot", "vpn_parked_apps", "wifi_only_apps"))
            assertFalse(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", key, "string", "ignored"))
        assertFalse(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "working_mode", "string", "VPN"))
        assertFalse(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "working_mode", "string", "UNKNOWN"))
        for (backend in listOf("SHIZUKU", "ROOT", "LADB"))
            assertTrue(FirewallBackupPolicy.shouldImport("HailFirewallPrefs", "working_mode", "string", backend))
    }

    private fun rejects(action: () -> Unit) {
        try {
            action()
            fail("A malformed known preference must reject the backup")
        } catch (_: IllegalArgumentException) {
        }
    }
}
