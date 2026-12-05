package com.aistra.hail.firewall.repo

import android.content.Context
import android.content.SharedPreferences
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.FirewallProtectionState
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.utils.ManualFirewallState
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
    val foregroundProtectionError: String = "",
    val manualIntent: Boolean = enabled,
    val requestedPackages: Set<String> = emptySet(),
    val verifiedPackages: Set<String> = emptySet(),
    val pendingBlocks: Set<String> = emptySet(),
    val pendingAllows: Set<String> = emptySet(),
    val protectionState: FirewallProtectionState = FirewallProtectionState.DISABLED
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
            key == ForegroundDetectionService.KEY_PROTECTION_ERROR ||
            key in setOf(ManualFirewallState.KEY_INTENT, ManualFirewallState.KEY_REQUESTED,
                ManualFirewallState.KEY_VERIFIED, ManualFirewallState.KEY_PENDING_BLOCKS,
                ManualFirewallState.KEY_PENDING_ALLOWS, ManualFirewallState.KEY_PENDING_CHAIN,
                ManualFirewallState.KEY_FAILURE_COUNT, ManualFirewallState.KEY_RECONCILING,
                ManualFirewallState.KEY_BOOT)
        ) {
            _state.value = loadState()
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun loadState(): FirewallState {
        val enabled = FirewallUtils.loadFirewallEnabled(prefs)
        val active = FreezeFirewall.activeKeys(context)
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
            foregroundProtectionError = prefs.getString(ForegroundDetectionService.KEY_PROTECTION_ERROR, "") ?: "",
            manualIntent = ManualFirewallState.intent(prefs),
            requestedPackages = ManualFirewallState.requestedKeys(prefs),
            verifiedPackages = ManualFirewallState.verifiedKeys(prefs),
            pendingBlocks = ManualFirewallState.pendingBlocks(prefs),
            pendingAllows = ManualFirewallState.pendingAllows(prefs),
            protectionState = ManualFirewallState.protection(prefs)
        )
    }

    fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
