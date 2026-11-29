package com.aistra.hail.firewall.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import com.aistra.hail.firewall.R

/** Compatibility destination for tiles, widgets and notifications: always open Hail's Firewall tab. */
class MainActivity : Activity() {
    companion object {
        const val EXTRA_OPEN_FIREWALL = "com.aistra.hail.extra.OPEN_FIREWALL"
        const val PREF_NAME = "HailFirewallPrefs"
        const val KEY_SELECTED_APPS = "selected_apps"
        const val KEY_SELECTED_COUNT = "selected_count"
        const val KEY_VPN_PARKED_APPS = "vpn_parked_apps"
        const val KEY_FAVORITE_APPS = "favorite_apps"
        const val KEY_FIREWALL_ENABLED = "firewall_enabled"
        const val KEY_ACTIVE_PACKAGES = "active_packages"
        const val KEY_FIREWALL_SAVED_ELAPSED = "firewall_saved_elapsed"
        const val KEY_SKIP_ENABLE_CONFIRM = "skip_enable_confirm" 
        const val KEY_SKIP_ERROR_DIALOG = "skip_error_dialog"
        const val KEY_SKIP_ANDROID11_INFO = "skip_android11_info"
        const val KEY_SKIP_VPN_INFO = "skip_vpn_info"
        const val KEY_KEEP_ERROR_APPS_SELECTED = "keep_error_apps_selected"
        const val KEY_SHOW_SYSTEM_APPS = "show_system_apps"
        const val KEY_SHOW_OTHER_PROFILES = "show_other_profiles"
        const val KEY_SHOW_APP_INFO_BUTTON = "show_app_info_button"
        const val KEY_MOVE_SELECTED_TOP = "move_selected_top"
        const val KEY_HIDE_UNBLOCKABLE_APPS = "hide_unblockable_apps"
        const val KEY_HIDE_NO_INTERNET_APPS = "hide_no_internet_apps"
        const val KEY_SELECTED_FONT = "selected_font"
        const val KEY_USE_DYNAMIC_COLOR = "use_dynamic_color"
        const val KEY_USE_AMOLED_BLACK = "use_amoled_black"
        const val KEY_USE_MONOCHROME = "use_monochrome"
        const val KEY_NIGHT_MODE = "night_mode"
        const val KEY_FIREWALL_MODE = "firewall_mode"
        const val KEY_SCREEN_LOCK_DELAY_SECONDS = "screen_lock_delay_seconds"
        const val DEFAULT_SCREEN_LOCK_DELAY_SECONDS = 2
        const val KEY_SMART_FOREGROUND_APP = "smart_foreground_app"
        const val KEY_AUTO_ENABLE_ON_SHIZUKU_START = "auto_enable_on_shizuku_start"
        const val KEY_SHIZUKU_SERVER_ID = "shizuku_server_id"
        const val KEY_APPLY_ROOT_RULES_AFTER_REBOOT = "apply_root_rules_after_reboot"
        const val KEY_WORKING_MODE = "working_mode"
        const val KEY_SORT_ORDER = "sort_order"

        const val ACTION_FIREWALL_STATE_CHANGED = "com.aistra.hail.firewall.ACTION_FIREWALL_STATE_CHANGED"
        const val EXTRA_FIREWALL_ENABLED = "state" 

        const val ACTION_FIREWALL_CONTROL = "shizuwall.CONTROL" 
        const val EXTRA_PACKAGES_CSV = "apps"

        const val KEY_FIREWALL_UPDATE_TS = "firewall_update_ts"
        const val KEY_APP_MONITOR_ENABLED = "app_monitor_enabled"
        const val KEY_AUTO_FIREWALL_NEW_APPS = "auto_firewall_new_apps"
        const val KEY_SHOW_FIREWALL_STATUS_NOTIFICATION = "show_firewall_status_notification"
        const val KEY_APP_MODES = "app_modes_json"
        const val KEY_MOBILE_ONLY_APPS = "mobile_only_apps"
        const val KEY_WIFI_ONLY_APPS = "wifi_only_apps"
        const val KEY_PROFILES = "profiles_json"
        const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"
        const val KEY_AUTO_ENABLE_ON_PROFILE_ACTIVATE = "auto_enable_on_profile_activate"
        const val KEY_TILE_COLLAPSE_SHADE = "tile_collapse_shade"
        const val KEY_REMEMBER_DISABLED_APPS = "remember_disabled_apps"
        const val KEY_LAST_SEEN_CHANGELOG = "last_seen_changelog"
        const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
        const val KEY_SKIPPED_UPDATE = "skipped_update"

        fun changelogId(context: Context): String {
            val config = android.content.res.Configuration(context.resources.configuration)
            config.setLocale(java.util.Locale.ENGLISH)
            val base = context.createConfigurationContext(config).getString(R.string.hail_fw_changelog_message)
            return java.security.MessageDigest.getInstance("SHA-256")
                .digest(base.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(16)
        }

        const val ACTION_APP_INSTALLED = "shizuwall.APP_INSTALLED"

        const val ACTION_PROFILE_CONTROL = "shizuwall.PROFILE"
        const val EXTRA_PROFILE_NAME = "profile"
        const val EXTRA_PROFILE_ID = "profile_id"

    }

    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
        packageManager.getLaunchIntentForPackage(packageName)?.let { target ->
            target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            target.putExtra(EXTRA_OPEN_FIREWALL, true)
            startActivity(target)
        }
        finish()
    }
}
