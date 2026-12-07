package com.aistra.hail.firewall.repo

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.FirewallProtectionState
import com.aistra.hail.firewall.utils.FirewallControlPresentation
import com.aistra.hail.firewall.utils.FirewallControlRequests
import com.aistra.hail.firewall.utils.FirewallEvidencePresentation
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
    val foregroundProtectionError: String = "",
    val manualIntent: Boolean = enabled,
    val requestedPackages: Set<String> = emptySet(),
    val verifiedPackages: Set<String> = emptySet(),
    val pendingBlocks: Set<String> = emptySet(),
    val pendingAllows: Set<String> = emptySet(),
    val protectionState: FirewallProtectionState = FirewallProtectionState.DISABLED,
    val pendingScopes: Set<String> = emptySet()
)

class FirewallStateRepository(private val context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<FirewallState> = _state

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (FirewallControlPresentation.changed(key) || key in setOf(
                MainActivity.KEY_SELECTED_APPS, MainActivity.KEY_APP_MODES, MainActivity.KEY_SHOW_SYSTEM_APPS,
                MainActivity.KEY_ACTIVE_PROFILE_ID, MainActivity.KEY_MOBILE_ONLY_APPS, MainActivity.KEY_WORKING_MODE,
                ForegroundDetectionService.KEY_PROTECTION_ERROR)) {
            _state.value = loadState()
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun loadState(): FirewallState {
        val enabled = FirewallUtils.loadFirewallEnabled(prefs)
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val savedBoot = prefs.getInt(ManualFirewallState.KEY_BOOT, -2)
        val intent = ManualFirewallState.intent(prefs)
        val pendingControl = FirewallControlRequests.pending(prefs) != null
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
            foregroundProtectionError = prefs.getString(ForegroundDetectionService.KEY_PROTECTION_ERROR, "") ?: "",
            manualIntent = intent,
            requestedPackages = ManualFirewallState.requestedKeys(prefs),
            verifiedPackages = FirewallEvidencePresentation.currentBootKeys(boot, savedBoot, ManualFirewallState.verifiedKeys(prefs)),
            pendingBlocks = ManualFirewallState.pendingBlocks(prefs),
            pendingAllows = ManualFirewallState.pendingAllows(prefs),
            pendingScopes = ManualFirewallState.pendingScopes(prefs),
            protectionState = FirewallEvidencePresentation.status(intent, boot, savedBoot, pendingControl,
                ManualFirewallState.protection(prefs))
        )
    }

    fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
