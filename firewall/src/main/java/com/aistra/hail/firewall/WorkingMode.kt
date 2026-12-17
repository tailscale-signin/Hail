package com.aistra.hail.firewall

import android.content.Context
import android.content.SharedPreferences
import com.aistra.hail.firewall.ui.MainActivity

enum class WorkingMode(val icon: Int) {
    SHIZUKU(R.drawable.hail_fw_ic_shizuku),
    LADB(R.drawable.hail_fw_adb_24px),
    ROOT(R.drawable.hail_fw_hashtag_24px);

    companion object {
        /** Retired choices never authorize a replacement backend to start. */
        fun migrateRemovedBackend(prefs: SharedPreferences) {
            val removedBackend = prefs.getString(MainActivity.KEY_WORKING_MODE, null) == "VPN"
            val retiredKeys = setOf("vpn_parked_apps", "skip_vpn_info", "privacy_restore_vpn_after_boot", "wifi_only_apps")
            if (!removedBackend && retiredKeys.none(prefs::contains)) return
            com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit {
                val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty() +
                    prefs.getStringSet("vpn_parked_apps", emptySet()).orEmpty()
                val edit = prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, selected)
                    .putInt(MainActivity.KEY_SELECTED_COUNT, selected.size)
                retiredKeys.forEach(edit::remove)
                if (removedBackend) {
                    // Retire tunnel-owned manual evidence and queued commands. Independent UID
                    // ownership and automatic freeze settings remain available for safe recovery.
                    prefs.all.keys.filter { it.startsWith("manual_firewall_") }.forEach(edit::remove)
                    edit.putString(MainActivity.KEY_WORKING_MODE, SHIZUKU.name)
                        .putBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
                        .putBoolean("manual_firewall_intent_v2", false)
                        .remove(MainActivity.KEY_FIREWALL_SAVED_ELAPSED)
                        .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet())
                        .remove(MainActivity.KEY_SMART_FOREGROUND_APP)
                }
                check(edit.commit()) { "Could not retire the removed firewall backend [POLICY_STORE_FAILED]" }
            }
        }

        fun of(context: Context): WorkingMode = fromName(
            context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE).getString(MainActivity.KEY_WORKING_MODE, null)
        )

        fun fromName(name: String?): WorkingMode {
            return try {
                if (name == null) SHIZUKU else valueOf(name)
            } catch (e: Exception) {
                SHIZUKU
            }
        }
    }
}
