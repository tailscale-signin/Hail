package com.aistra.hail.ui.privacy

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import com.aistra.hail.HailApp
import com.aistra.hail.R
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.privacy.FirewallNotificationPrivacy
import com.aistra.hail.firewall.privacy.FirewallPrivacy
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.privacy.HailPrivacySettings
import com.aistra.hail.privacy.PrivacyAutomationSettings
import com.aistra.hail.privacy.PrivacyRuntime
import com.aistra.hail.ui.DeviceUnlock
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.theme.AppTheme
import com.aistra.hail.utils.DecisionLog
import com.aistra.hail.utils.DiagnosticPrivacy
import com.aistra.hail.utils.HShortcuts
import com.aistra.hail.utils.HUI
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.zhanghai.compose.preference.ProvidePreferenceLocals
import me.zhanghai.compose.preference.SwitchPreference
import me.zhanghai.compose.preference.preference
import me.zhanghai.compose.preference.preferenceCategory

/** Saved privacy preferences only. Opening this screen never checks or reapplies protection. */
class PrivacyShieldFragment : MainFragment() {
    private var preferences by mutableStateOf(PrivacyPreferences())
    private var lockdownRequested by mutableStateOf(PrivacyRuntime.state.value.lockdownRequested)
    private var lockdownBusy by mutableStateOf(PrivacyRuntime.state.value.busy)
    private var lockdownRequestPending by mutableStateOf(false)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        readPreferences()
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onBackground) {
                        ProvidePreferenceLocals { PrivacyScreen() }
                    }
                }
            }
        }
    }

    override fun onViewCreated(view: View, state: Bundle?) {
        super.onViewCreated(view, state)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                PrivacyRuntime.state.map { it.lockdownRequested to it.busy }.distinctUntilChanged()
                    .collect { (requested, busy) ->
                        lockdownRequested = requested
                        lockdownBusy = busy
                    }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        readPreferences()
    }

    private fun readPreferences() {
        val context = requireContext().applicationContext
        preferences = PrivacyPreferences(
            lockHail = HailData.biometricLogin,
            requireDeviceUnlock = HailPrivacySettings.requireDeviceUnlock(context),
            hideFromRecents = HailPrivacySettings.hideFromRecents(context),
            recentShortcuts = HailData.recentShortcuts,
            launchGuard = PrivacyEnforcementCoordinator.launchGuardEnabled(context),
            strictLaunch = PrivacyEnforcementCoordinator.strictLaunchEnabled(context),
            automation = PrivacyRuntime.settings(context),
            restoreFirewall = FirewallPrivacy.automaticRestorationEnabled(context),
            restorationSupported = FirewallPrivacy.automaticRestorationSupported(context),
            launchToast = FirewallPrivacy.launchToastEnabled(context),
            hideNotificationDetails = FirewallNotificationPrivacy.hideAppDetails(context),
            recordDiagnostics = DecisionLog.enabled,
            redactDiagnostics = DiagnosticPrivacy.enabled(context)
        )
    }

    private fun changePreference(change: (Context) -> Unit) {
        try {
            change(requireContext().applicationContext)
        } catch (_: RuntimeException) {
            HUI.showToast(R.string.privacy_setting_failed)
        } finally {
            readPreferences()
        }
    }

    private fun setLockHail(enabled: Boolean) {
        if (enabled && !DeviceUnlock.available(requireContext())) {
            HUI.showToast(R.string.unlock_unavailable)
            return
        }
        changePreference { context ->
            if (enabled) {
                HShortcuts.removeAllDynamicShortcuts()
                HShortcuts.addDynamicShortcutAction(HailData.dynamicShortcutAction)
            }
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean(HailData.BIOMETRIC_LOGIN, enabled).apply()
        }
    }

    private fun requestLockdown(enabled: Boolean) {
        if (lockdownBusy || lockdownRequestPending) return
        lockdownRequestPending = true
        val operation = try {
            PrivacyRuntime.requestLockdownChange(requireContext().applicationContext, enabled)
        } catch (_: RuntimeException) {
            lockdownRequestPending = false
            HUI.showToast(R.string.privacy_lockdown_change_failed)
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                // Cancelling this lifecycle waiter does not cancel the application-owned operation.
                operation.join()
                val completed = PrivacyRuntime.state.value
                lockdownRequested = completed.lockdownRequested
                lockdownBusy = completed.busy
                if (completed.lockdownRequested != enabled) HUI.showToast(R.string.privacy_lockdown_change_failed)
            } finally {
                lockdownRequestPending = false
            }
        }
    }

    @Composable private fun PrivacyScreen() {
        val current = preferences
        val firewallSupported = Build.VERSION.SDK_INT >= 33
        val foregroundSupported = Build.VERSION.SDK_INT >= 30
        var editDelay by rememberSaveable { mutableStateOf(false) }
        if (editDelay) RefreezeDelayDialog(current.automation.delaySeconds,
            dismiss = { editDelay = false },
            save = { seconds ->
                changePreference { PrivacyRuntime.setRefreezeDelay(it, seconds) }
                editDelay = false
            })

        LazyColumn(Modifier.fillMaxSize()) {
            preferenceCategory(key = "access", title = { Text(stringResource(R.string.privacy_access_title)) })
            privacySwitch(R.string.privacy_lock_hail, R.string.privacy_lock_hail_summary, current.lockHail,
                change = ::setLockHail)
            privacySwitch(R.string.privacy_require_device_unlock, R.string.privacy_require_device_unlock_summary,
                current.requireDeviceUnlock) { enabled ->
                changePreference { HailPrivacySettings.setRequireDeviceUnlock(it, enabled) }
            }
            privacySwitch(R.string.privacy_hide_recents, R.string.privacy_hide_recents_summary, current.hideFromRecents) { enabled ->
                changePreference { HailPrivacySettings.setHideFromRecents(it, enabled) }
            }
            privacySwitch(R.string.privacy_recent_shortcuts,
                if (current.lockHail) R.string.privacy_recent_shortcuts_locked else R.string.privacy_recent_shortcuts_summary,
                current.recentShortcuts, enabled = !current.lockHail) { enabled ->
                changePreference {
                    PreferenceManager.getDefaultSharedPreferences(it).edit()
                        .putBoolean(HailData.RECENT_SHORTCUTS, enabled).apply()
                    if (!enabled) HailApp.app.clearRecentShortcuts()
                }
            }

            item("access_divider") { HorizontalDivider() }
            preferenceCategory(key = "automatic_protection", title = { Text(stringResource(R.string.privacy_automation_title)) })
            privacySwitch(R.string.privacy_guard_enabled,
                if (firewallSupported) R.string.privacy_guard_summary else R.string.privacy_firewall_requirement,
                current.launchGuard, enabled = firewallSupported) { enabled ->
                changePreference { PrivacyEnforcementCoordinator.setLaunchGuardEnabled(it, enabled) }
            }
            privacySwitch(R.string.privacy_guard_strict, R.string.privacy_guard_strict_summary,
                current.strictLaunch, enabled = firewallSupported && current.launchGuard) { enabled ->
                changePreference { PrivacyEnforcementCoordinator.setStrictLaunch(it, enabled) }
            }
            privacySwitch(R.string.privacy_refreeze_enabled,
                if (foregroundSupported) R.string.privacy_refreeze_summary else R.string.privacy_foreground_requirement,
                current.automation.refreezeOnLeave, enabled = foregroundSupported) { enabled ->
                changePreference { PrivacyRuntime.setRefreezeOnLeave(it, enabled) }
            }
            preference(key = "refreeze_delay", title = { Text(stringResource(R.string.privacy_refreeze_delay)) },
                summary = { Text(pluralStringResource(R.plurals.privacy_refreeze_delay_value,
                    current.automation.delaySeconds, current.automation.delaySeconds)) },
                enabled = foregroundSupported && current.automation.refreezeOnLeave,
                onClick = { editDelay = true })
            privacySwitch(R.string.privacy_lockdown_enabled, R.string.privacy_lockdown_summary,
                lockdownRequested, enabled = !lockdownBusy && !lockdownRequestPending && (firewallSupported || lockdownRequested),
                change = ::requestLockdown)
            privacySwitch(R.string.privacy_lockdown_screen_off,
                if (firewallSupported) R.string.privacy_lockdown_screen_off_summary else R.string.privacy_firewall_requirement,
                current.automation.lockdownOnScreenOff,
                enabled = firewallSupported || current.automation.lockdownOnScreenOff) { enabled ->
                changePreference { PrivacyRuntime.setLockdownOnScreenOff(it, enabled) }
            }
            privacySwitch(R.string.privacy_restore_enabled,
                when {
                    !firewallSupported -> R.string.privacy_firewall_requirement
                    !current.restorationSupported -> R.string.privacy_restore_requirement
                    else -> R.string.privacy_restore_summary
                }, current.restoreFirewall, enabled = current.restorationSupported) { enabled ->
                changePreference { check(FirewallPrivacy.setAutomaticRestorationEnabled(it, enabled)) }
            }

            item("protection_divider") { HorizontalDivider() }
            preferenceCategory(key = "notifications", title = { Text(stringResource(R.string.privacy_notifications_title)) })
            privacySwitch(R.string.privacy_firewall_launch_toast,
                if (firewallSupported) R.string.privacy_firewall_launch_toast_summary else R.string.privacy_firewall_requirement,
                current.launchToast, enabled = firewallSupported) { enabled ->
                changePreference { FirewallPrivacy.setLaunchToastEnabled(it, enabled) }
            }
            privacySwitch(R.string.privacy_hide_notification_details,
                if (foregroundSupported) R.string.privacy_hide_notification_details_summary else R.string.privacy_notifications_requirement,
                current.hideNotificationDetails, enabled = foregroundSupported) { enabled ->
                changePreference { FirewallNotificationPrivacy.setHideAppDetails(it, enabled) }
            }

            item("notifications_divider") { HorizontalDivider() }
            preferenceCategory(key = "diagnostics", title = { Text(stringResource(R.string.privacy_diagnostics_title)) })
            privacySwitch(R.string.privacy_record_diagnostics, R.string.privacy_record_diagnostics_summary,
                current.recordDiagnostics) { enabled -> changePreference { DecisionLog.setEnabled(enabled) } }
            privacySwitch(R.string.privacy_diagnostics_enabled, R.string.privacy_diagnostics_summary,
                current.redactDiagnostics) { enabled ->
                changePreference { DiagnosticPrivacy.setEnabled(it, enabled) }
            }
        }
    }

    private data class PrivacyPreferences(
        val lockHail: Boolean = false,
        val requireDeviceUnlock: Boolean = false,
        val hideFromRecents: Boolean = false,
        val recentShortcuts: Boolean = false,
        val launchGuard: Boolean = true,
        val strictLaunch: Boolean = true,
        val automation: PrivacyAutomationSettings = PrivacyAutomationSettings(),
        val restoreFirewall: Boolean = false,
        val restorationSupported: Boolean = false,
        val launchToast: Boolean = true,
        val hideNotificationDetails: Boolean = false,
        val recordDiagnostics: Boolean = false,
        val redactDiagnostics: Boolean = false
    )
}

private fun LazyListScope.privacySwitch(@StringRes title: Int, @StringRes summary: Int,
                                      checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    item(key = title, contentType = "SwitchPreference") {
        SwitchPreference(value = checked, onValueChange = change, enabled = enabled,
            title = { Text(stringResource(title)) }, summary = { Text(stringResource(summary)) })
    }
}

@Composable private fun RefreezeDelayDialog(seconds: Int, dismiss: () -> Unit, save: (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf(seconds.toString()) }
    val delay = text.toIntOrNull()
    val valid = delay != null && delay in 1..300
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.privacy_refreeze_delay)) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it.filter(Char::isDigit).take(3) },
                label = { Text(stringResource(R.string.privacy_refreeze_delay_input)) },
                supportingText = { Text(stringResource(R.string.privacy_refreeze_delay_invalid)) },
                isError = text.isNotEmpty() && !valid, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) save(requireNotNull(delay)) }))
        },
        confirmButton = {
            TextButton(onClick = { if (valid) save(requireNotNull(delay)) }, enabled = valid) {
                Text(stringResource(R.string.privacy_save))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } })
}
