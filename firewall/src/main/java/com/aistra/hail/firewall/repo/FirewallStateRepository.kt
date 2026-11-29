package com.aistra.hail.firewall.repo

import android.content.Context
import android.content.SharedPreferences
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class FirewallState(
    val enabled: Boolean,
    val activePackages: Set<String>,
    val selectedApps: Set<String> = emptySet(),
    val appModesJson: String = "{}",
    val firewallMode: String = FirewallMode.DEFAULT.name,
    val showSystemApps: Boolean = false,
    val activeProfileId: String? = null,
    val mobileOnlyApps: Set<String> = emptySet(),
    val wifiOnlyApps: Set<String> = emptySet(),
    val foregroundProtectionError: String = ""
)

class FirewallStateRepository(private val context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<FirewallState> = _state

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == MainActivity.KEY_FIREWALL_ENABLED ||
            key == MainActivity.KEY_ACTIVE_PACKAGES ||
            key == MainActivity.KEY_FIREWALL_UPDATE_TS ||
            key == MainActivity.KEY_SELECTED_APPS ||
            key == MainActivity.KEY_APP_MODES ||
            key == MainActivity.KEY_FIREWALL_MODE ||
            key == MainActivity.KEY_SHOW_SYSTEM_APPS ||
            key == MainActivity.KEY_ACTIVE_PROFILE_ID ||
            key == MainActivity.KEY_MOBILE_ONLY_APPS ||
            key == MainActivity.KEY_WIFI_ONLY_APPS ||
            key == MainActivity.KEY_WORKING_MODE ||
            key == ForegroundDetectionService.KEY_PROTECTION_ERROR
        ) {
            _state.value = loadState()
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun loadState(): FirewallState {
        val enabled = prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
        val active = prefs.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet()) ?: emptySet()
        val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()) ?: emptySet()
        return FirewallState(
            enabled = enabled,
            activePackages = active,
            selectedApps = selected,
            appModesJson = prefs.getString(MainActivity.KEY_APP_MODES, "{}") ?: "{}",
            firewallMode = prefs.getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name)
                ?: FirewallMode.DEFAULT.name,
            showSystemApps = prefs.getBoolean(MainActivity.KEY_SHOW_SYSTEM_APPS, false),
            activeProfileId = prefs.getString(MainActivity.KEY_ACTIVE_PROFILE_ID, null),
            mobileOnlyApps = PerUidFirewall.mobileOnlyKeys(context),
            wifiOnlyApps = PerUidFirewall.wifiOnlyKeys(context),
            foregroundProtectionError = prefs.getString(ForegroundDetectionService.KEY_PROTECTION_ERROR, "") ?: ""
        )
    }

    fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
