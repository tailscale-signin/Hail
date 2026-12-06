package com.aistra.hail.ui.firewall

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.ManualFirewallState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Migration exercises real preference transactions in disposable stores, without a live backend. */
@RunWith(AndroidJUnit4::class)
class WorkingModeMigrationTest {
    @Test fun retiredBackendClearsManualAndQueuedEnableIntentWithoutLosingSelection() = isolated { prefs ->
        seedManualProtection(prefs, "VPN")
        prefs.edit()
            .putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("selected.app", "shared.app"))
            .putStringSet("vpn_parked_apps", setOf("parked.app", "shared.app"))
            .putBoolean("skip_vpn_info", true)
            .putBoolean("privacy_restore_vpn_after_boot", true)
            .putStringSet("wifi_only_apps", setOf("selected.app"))
            .commit()

        assertTrue("The legacy queued On is initially live", ManualFirewallState.intent(prefs))
        WorkingMode.migrateRemovedBackend(prefs)

        assertEquals(WorkingMode.SHIZUKU.name, prefs.getString(MainActivity.KEY_WORKING_MODE, null))
        assertFalse(prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, true))
        assertFalse("A queued command must not activate the replacement backend", ManualFirewallState.intent(prefs))
        assertFalse(ManualFirewallState.hasPending(prefs))
        assertTrue(ManualFirewallState.requestedKeys(prefs).isEmpty())
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        assertTrue(ManualFirewallState.retryableKeys(prefs).isEmpty())
        assertTrue(ManualFirewallState.pendingScopes(prefs).isEmpty())
        assertEquals(setOf(ManualFirewallState.KEY_INTENT), prefs.all.keys.filter { it.startsWith("manual_firewall_") }.toSet())
        assertEquals(setOf("selected.app", "shared.app", "parked.app"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, null))
        assertEquals(3, prefs.getInt(MainActivity.KEY_SELECTED_COUNT, -1))
        assertTrue(prefs.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, null).orEmpty().isEmpty())
        assertFalse(prefs.contains(MainActivity.KEY_FIREWALL_SAVED_ELAPSED))
        assertFalse(prefs.contains(MainActivity.KEY_SMART_FOREGROUND_APP))
        assertRetiredOptionsAbsent(prefs)
        // Saved reconnect preferences cannot enable anything when manual intent is Off.
        assertTrue(prefs.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false))
    }

    @Test fun migrationPreservesIndependentOwnershipAndIsIdempotent() = isolated { prefs ->
        seedManualProtection(prefs, "VPN")
        val independent = mapOf<String, Any>(
            "freeze_firewall_owners" to setOf("frozen.app"),
            "freeze_firewall_pending" to setOf("pending.app"),
            "freeze_firewall_pending_releases_v2" to setOf("releasing.app"),
            "freeze_firewall_verified_keys" to setOf("frozen.app"),
            "freeze_firewall_verified_boot" to 7,
            "privacy_lockdown_network_v3" to setOf("locked.app"),
            "privacy_lockdown_releasing_v3" to setOf("old.locked.app"),
            "privacy_lockdown_uids_v3" to "{\"locked.app\":10123,\"old.locked.app\":10124}",
            // The UID journal is independent even when an old preference-based record is present.
            "journal" to "{\"10123:3\":{\"baseline\":0,\"last\":2}}",
            "unrelated_theme" to "dark",
            "block_network_when_frozen" to true
        )
        prefs.edit().apply {
            independent.forEach { (key, value) ->
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is String -> putString(key, value)
                    is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
        }.commit()

        WorkingMode.migrateRemovedBackend(prefs)
        independent.forEach { (key, value) -> assertEquals("Preserved $key", value, prefs.all[key]) }
        val once = prefs.all.toMap()
        repeat(3) { WorkingMode.migrateRemovedBackend(prefs) }
        assertEquals("Repeated initialization must not create new policy or recovery work", once, prefs.all)
    }

    @Test fun supportedBackendCleanupDoesNotDisableExistingProtection() {
        for (mode in listOf(WorkingMode.ROOT, WorkingMode.LADB, WorkingMode.SHIZUKU)) isolated { prefs ->
            seedManualProtection(prefs, mode.name)
            prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("selected.app"))
                .putStringSet("vpn_parked_apps", setOf("parked.app"))
                .putBoolean("skip_vpn_info", true)
                .putBoolean("privacy_restore_vpn_after_boot", true)
                .putStringSet("wifi_only_apps", setOf("selected.app"))
                .commit()
            val live = prefs.all.filterKeys { it.startsWith("manual_firewall_") || it in setOf(
                MainActivity.KEY_WORKING_MODE, MainActivity.KEY_FIREWALL_ENABLED,
                MainActivity.KEY_FIREWALL_SAVED_ELAPSED, MainActivity.KEY_ACTIVE_PACKAGES,
                MainActivity.KEY_SMART_FOREGROUND_APP, MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START) }

            WorkingMode.migrateRemovedBackend(prefs)

            live.forEach { (key, value) -> assertEquals("$mode preserves $key", value, prefs.all[key]) }
            assertTrue("$mode retains existing intent", ManualFirewallState.intent(prefs))
            assertEquals(setOf("selected.app", "parked.app"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, null))
            assertRetiredOptionsAbsent(prefs)
            val once = prefs.all.toMap()
            WorkingMode.migrateRemovedBackend(prefs)
            assertEquals(once, prefs.all)
        }
    }

    private fun seedManualProtection(prefs: SharedPreferences, backend: String) {
        assertTrue(prefs.edit().putString(MainActivity.KEY_WORKING_MODE, backend)
            .putBoolean(MainActivity.KEY_FIREWALL_ENABLED, true)
            .putBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, true)
            .putLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, 123L)
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, setOf("selected.app"))
            .putString(MainActivity.KEY_SMART_FOREGROUND_APP, "visible.app")
            .putBoolean(ManualFirewallState.KEY_INTENT, true)
            .putStringSet(ManualFirewallState.KEY_REQUESTED, setOf("selected.app"))
            .putStringSet(ManualFirewallState.KEY_VERIFIED, setOf("selected.app"))
            .putStringSet(ManualFirewallState.KEY_PENDING_BLOCKS, setOf("pending.app"))
            .putStringSet(ManualFirewallState.KEY_PENDING_ALLOWS, setOf("released.app"))
            .putStringSet(ManualFirewallState.KEY_PENDING_SCOPES, setOf("selected.app"))
            .putStringSet(ManualFirewallState.KEY_RETRYABLE, setOf("pending.app", "_chain3"))
            .putString(ManualFirewallState.KEY_PENDING_CHAIN, "ENABLE")
            .putBoolean(ManualFirewallState.KEY_RECONCILING, true)
            .putLong("manual_firewall_control_id_v1", 12L)
            .putBoolean("manual_firewall_control_enabled_v1", true)
            .putInt("manual_firewall_control_boot_v1", 7)
            .putString("manual_firewall_control_source_v1", "TILE")
            .putBoolean("manual_firewall_control_toggle_v1", true)
            .putString("manual_firewall_control_profile_id_v1", "saved-profile")
            .putString("manual_firewall_control_profile_json_v1", "{\"id\":\"saved-profile\"}")
            .commit())
    }

    private fun assertRetiredOptionsAbsent(prefs: SharedPreferences) {
        for (key in listOf("vpn_parked_apps", "skip_vpn_info", "privacy_restore_vpn_after_boot", "wifi_only_apps"))
            assertFalse("Retired option $key was removed", prefs.contains(key))
    }

    private fun isolated(block: (SharedPreferences) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "working_mode_migration_test_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try { block(prefs) }
        finally {
            prefs.edit().clear().commit()
            if (Build.VERSION.SDK_INT >= 24) context.deleteSharedPreferences(name)
        }
    }
}
