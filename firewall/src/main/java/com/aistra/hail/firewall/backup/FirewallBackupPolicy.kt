package com.aistra.hail.firewall.backup

import org.json.JSONArray
import org.json.JSONObject

/** Only known user settings can cross the manual-backup boundary. */
object FirewallBackupPolicy {
    private val mainTypes = buildMap<String, String> {
        fun fields(type: String, vararg keys: String) = keys.forEach { put(it, type) }
        fields("boolean", "skip_enable_confirm", "skip_error_dialog", "skip_android11_info",
            "keep_error_apps_selected", "show_system_apps", "show_other_profiles", "show_app_info_button",
            "move_selected_top", "hide_unblockable_apps", "hide_no_internet_apps", "use_dynamic_color",
            "use_amoled_black", "use_monochrome", "auto_enable_on_shizuku_start", "apply_root_rules_after_reboot",
            "app_monitor_enabled", "auto_firewall_new_apps", "show_firewall_status_notification",
            "auto_enable_on_profile_activate", "tile_collapse_shade", "remember_disabled_apps", "auto_check_updates",
            "show_whitelist_prompt", "has_asked_notif", "floating_button_enabled", "floating_button_edge_snap",
            "floating_button_disable_dim", "privacy_firewall_launch_toast", "privacy_launch_guard", "privacy_strict_launch",
            "privacy_hide_notification_details", "freeze_firewall_automatic_enabled")
        fields("string", "selected_font", "firewall_mode", "working_mode", "sort_order", "app_modes_json",
            "profiles_json", "active_profile_id", "last_seen_changelog", "skipped_update", "appearance_locale")
        fields("string_set", "selected_apps", "favorite_apps", "mobile_only_apps")
        fields("int", "selected_count", "night_mode", "screen_lock_delay_seconds", "floating_button_idle_opacity",
            "floating_button_size", "floating_button_fade_delay")
    }
    private val widgetKey = Regex("(?:profile_widget|widget_theme)_([1-9][0-9]{0,9})")

    /** Unknown, cached, security and live-state keys are deliberately not restored. */
    fun expectedType(store: String, key: String): String? = when (store) {
        "HailFirewallPrefs" -> mainTypes[key] ?: widgetKey.matchEntire(key)
            ?.takeIf { it.groupValues[1].toIntOrNull() != null }?.let { "string" }
        "hail_firewall_ui" -> if (key in setOf("onboarding_complete", "tour_shown")) "boolean" else null
        "hail_firewall_adb" -> when (key) {
            "host" -> "string"
            "port", "pairing_port" -> "int"
            else -> null
        }
        else -> null
    }

    /** False means safely ignored. A malformed known setting rejects the entire backup. */
    fun shouldImport(store: String, key: String, declaredType: String, value: Any?): Boolean {
        val expected = expectedType(store, key) ?: return false
        require(declaredType == expected) { "Wrong type for Firewall setting: $key" }
        val valid = when (expected) {
            "boolean" -> value is Boolean
            "string" -> value is String || value == JSONObject.NULL
            "int" -> value is Number && value.toLong() in Int.MIN_VALUE..Int.MAX_VALUE &&
                value.toDouble() == value.toLong().toDouble()
            "string_set" -> value is JSONArray && (0 until value.length()).all { value.opt(it) is String }
            else -> false
        }
        require(valid) { "Invalid value for Firewall setting: $key" }
        if (store == "HailFirewallPrefs" && key == "working_mode" && value !in setOf("SHIZUKU", "ROOT", "LADB")) return false
        return true
    }
}
