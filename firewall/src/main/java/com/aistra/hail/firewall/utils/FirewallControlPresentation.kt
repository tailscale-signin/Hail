package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity

internal object FirewallControlPresentation {
    fun state(context: Context, prefs: SharedPreferences): FirewallControlState {
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val savedBoot = prefs.getInt(ManualFirewallState.KEY_BOOT, -2)
        val intent = ManualFirewallState.intent(prefs)
        val pendingControl = FirewallControlRequests.pending(prefs) != null
        return FirewallControlState(intent, FirewallOperations.state.value.busy || pendingControl,
            FirewallEvidencePresentation.status(intent, boot, savedBoot, pendingControl, ManualFirewallState.protection(prefs)),
            FirewallEvidencePresentation.currentBootKeys(boot, savedBoot, ManualFirewallState.verifiedKeys(prefs))
                .intersect(ManualFirewallState.requestedKeys(prefs)).size,
            (ManualFirewallState.pendingBlocks(prefs) + ManualFirewallState.pendingAllows(prefs) +
                ManualFirewallState.pendingScopes(prefs)).size,
            ManualFirewallState.pendingChain(prefs).isNotEmpty(),
            FreezeFirewall.verifiedKeys(context, prefs).intersect(FreezeFirewall.owners(prefs)).size,
            FreezeFirewall.tracked(context).isNotEmpty())
    }

    fun title(context: Context, state: FirewallControlState): String = context.getString(when (state.status) {
        FirewallControlState.Status.UPDATING -> R.string.hail_fw_control_updating
        FirewallControlState.Status.ON -> R.string.hail_fw_control_on
        FirewallControlState.Status.PARTIAL -> R.string.hail_fw_control_partial
        FirewallControlState.Status.RECOVERING -> R.string.hail_fw_control_recovering
        FirewallControlState.Status.FAILED -> R.string.hail_fw_control_failed
        FirewallControlState.Status.OFF -> R.string.hail_fw_control_off
        FirewallControlState.Status.CLEANUP_PENDING -> R.string.hail_fw_control_cleanup_pending
    })

    fun detail(context: Context, state: FirewallControlState): String = buildList {
        if (state.manualIntent || state.pending > 0 || state.pendingChain)
            add(context.getString(R.string.hail_fw_control_counts, state.verified, state.pending))
        if (state.pendingChain) add(context.getString(R.string.hail_fw_control_chain_pending))
        if (state.automaticPresent)
            add(context.getString(R.string.hail_fw_control_automatic_count, state.automaticVerified))
    }.joinToString(" · ")

    fun changed(key: String?): Boolean = key == null || key.startsWith("manual_firewall_") ||
        key.startsWith("freeze_firewall_") || key.startsWith("privacy_lockdown_") || key in setOf(MainActivity.KEY_FIREWALL_ENABLED,
        MainActivity.KEY_ACTIVE_PACKAGES, MainActivity.KEY_FIREWALL_SAVED_ELAPSED,
        MainActivity.KEY_FIREWALL_MODE, MainActivity.KEY_FIREWALL_UPDATE_TS, MainActivity.KEY_SELECTED_APPS,
        MainActivity.KEY_APP_MODES, MainActivity.KEY_MOBILE_ONLY_APPS, MainActivity.KEY_WORKING_MODE,
        MainActivity.KEY_SHOW_OTHER_PROFILES)
}
