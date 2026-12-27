package com.aistra.hail.ui.privacy

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Shortcut
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
import com.aistra.hail.firewall.ui.MainActivity as FirewallSettings
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.privacy.HailPrivacySettings
import com.aistra.hail.privacy.PrivacyAutomationPolicy
import com.aistra.hail.privacy.PrivacyAutomationSettings
import com.aistra.hail.privacy.PrivacyRuntime
import com.aistra.hail.ui.DeviceUnlock
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.theme.AppTheme
import com.aistra.hail.utils.DecisionLog
import com.aistra.hail.utils.DiagnosticPrivacy
import com.aistra.hail.utils.HShortcuts
import com.aistra.hail.utils.HUI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Privacy controls. Opening this screen only observes existing protection state. */
class PrivacyShieldFragment : MainFragment() {
    private var preferences by mutableStateOf(PrivacyPreferences())
    private var lockdownRequested by mutableStateOf(PrivacyRuntime.state.value.lockdownRequested)
    private var lockdownBusy by mutableStateOf(PrivacyRuntime.state.value.busy)
    private var lockdownRequestPending by mutableStateOf(false)
    private var changingFrozenAppProtection by mutableStateOf(false)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        readPreferences()
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onBackground) { PrivacyScreen() }
                }
            }
        }
    }

    override fun onViewCreated(view: View, state: Bundle?) {
        super.onViewCreated(view, state)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val app = requireContext().applicationContext
                val savedFirewall = app.getSharedPreferences(FirewallSettings.PREF_NAME, Context.MODE_PRIVATE)
                val savedHail = PreferenceManager.getDefaultSharedPreferences(app)
                val settingsLifecycle = viewLifecycleOwner.lifecycle
                // Backup restore and backend changes can update either store while this view stays visible.
                val observed = setOf(
                    FreezeFirewall.KEY_AUTOMATIC_ENABLED, PrivacyEnforcementCoordinator.KEY_LAUNCH_GUARD,
                    PrivacyEnforcementCoordinator.KEY_STRICT_LAUNCH, FirewallNotificationPrivacy.KEY_HIDE_APP_DETAILS,
                    FirewallPrivacy.KEY_LAUNCH_TOAST, FirewallSettings.KEY_WORKING_MODE,
                    FirewallSettings.KEY_AUTO_ENABLE_ON_SHIZUKU_START, FirewallSettings.KEY_APPLY_ROOT_RULES_AFTER_REBOOT,
                    HailData.BIOMETRIC_LOGIN, HailData.RECENT_SHORTCUTS, HailPrivacySettings.REQUIRE_DEVICE_UNLOCK,
                    HailPrivacySettings.HIDE_FROM_RECENTS, PrivacyAutomationPolicy.REFREEZE_ON_LEAVE,
                    PrivacyAutomationPolicy.REFREEZE_DELAY, PrivacyAutomationPolicy.LOCKDOWN_ON_SCREEN_OFF,
                    DecisionLog.PREF, DiagnosticPrivacy.KEY)
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if ((key == null || key in observed) &&
                        settingsLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) readPreferences()
                }
                savedFirewall.registerOnSharedPreferenceChangeListener(listener)
                savedHail.registerOnSharedPreferenceChangeListener(listener)
                try {
                    // A request can finish after this view resumes from recreation.
                    readPreferences()
                    PrivacyRuntime.state.map { it.lockdownRequested to it.busy }.distinctUntilChanged()
                        .collect { (requested, busy) ->
                            lockdownRequested = requested
                            lockdownBusy = busy
                        }
                } finally {
                    savedFirewall.unregisterOnSharedPreferenceChangeListener(listener)
                    savedHail.unregisterOnSharedPreferenceChangeListener(listener)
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
            firewallFrozenApps = FreezeFirewall.automaticEnabled(context),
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

    private fun setFrozenAppProtection(enabled: Boolean) {
        if (changingFrozenAppProtection) return
        val context = requireContext().applicationContext
        changingFrozenAppProtection = true
        val operation = try {
            FreezeFirewall.requestAutomaticEnabled(context, enabled)
        } catch (_: RuntimeException) {
            changingFrozenAppProtection = false
            HUI.showToast(R.string.privacy_setting_failed)
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                // This waiter may be cancelled; the application-owned setting request continues.
                val accepted = operation.await()
                if (!accepted) HUI.showToast(R.string.privacy_setting_failed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                HUI.showToast(R.string.privacy_setting_failed)
            } finally {
                changingFrozenAppProtection = false
                if (isAdded) readPreferences()
            }
        }
    }

    @Composable private fun PrivacyScreen() {
        val current = preferences
        val firewallSupported = Build.VERSION.SDK_INT >= 33
        val foregroundSupported = Build.VERSION.SDK_INT >= 30
        LazyColumn(modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item("access") {
                PrivacySection(R.string.privacy_access_title) {
                    PrivacySwitch(Icons.Outlined.Fingerprint, R.string.privacy_lock_hail,
                        R.string.privacy_lock_hail_summary, current.lockHail, change = ::setLockHail)
                    PrivacySwitch(Icons.Outlined.Lock, R.string.privacy_require_device_unlock,
                        R.string.privacy_require_device_unlock_summary, current.requireDeviceUnlock) { enabled ->
                        changePreference { HailPrivacySettings.setRequireDeviceUnlock(it, enabled) }
                    }
                    PrivacySwitch(Icons.Outlined.History, R.string.privacy_hide_recents,
                        R.string.privacy_hide_recents_summary, current.hideFromRecents) { enabled ->
                        changePreference { HailPrivacySettings.setHideFromRecents(it, enabled) }
                    }
                    PrivacySwitch(Icons.AutoMirrored.Outlined.Shortcut, R.string.privacy_recent_shortcuts,
                        R.string.privacy_recent_shortcuts_summary, current.recentShortcuts,
                        enabled = !current.lockHail,
                        unavailableReason = if (current.lockHail) R.string.privacy_recent_shortcuts_locked else null) { enabled ->
                        changePreference {
                            PreferenceManager.getDefaultSharedPreferences(it).edit()
                                .putBoolean(HailData.RECENT_SHORTCUTS, enabled).apply()
                            if (!enabled) HailApp.app.clearRecentShortcuts()
                        }
                    }
                }
            }
            item("automatic_protection") {
                PrivacySection(R.string.privacy_automation_title) {
                    PrivacySwitch(Icons.Outlined.Shield, R.string.privacy_guard_enabled,
                        R.string.privacy_guard_summary, current.launchGuard, enabled = firewallSupported,
                        unavailableReason = if (!firewallSupported) R.string.privacy_firewall_requirement else null) { enabled ->
                        changePreference { PrivacyEnforcementCoordinator.setLaunchGuardEnabled(it, enabled) }
                    }
                    PrivacySwitch(Icons.Outlined.Security, R.string.privacy_guard_strict,
                        R.string.privacy_guard_strict_summary, current.strictLaunch,
                        enabled = firewallSupported && current.launchGuard,
                        unavailableReason = when {
                            !firewallSupported -> R.string.privacy_firewall_requirement
                            !current.launchGuard -> R.string.privacy_strict_requires_launch_guard
                            else -> null
                        }) { enabled ->
                        changePreference { PrivacyEnforcementCoordinator.setStrictLaunch(it, enabled) }
                    }
                    PrivacySwitch(Icons.Outlined.Shield, R.string.privacy_firewall_frozen_apps,
                        R.string.privacy_firewall_frozen_apps_help, current.firewallFrozenApps,
                        enabled = !changingFrozenAppProtection && (firewallSupported || current.firewallFrozenApps),
                        unavailableReason = if (!firewallSupported) R.string.privacy_firewall_requirement else null,
                        change = ::setFrozenAppProtection)
                    PrivacySwitch(Icons.Outlined.AcUnit, R.string.privacy_refreeze_enabled,
                        R.string.privacy_refreeze_summary, current.automation.refreezeOnLeave,
                        enabled = foregroundSupported || current.automation.refreezeOnLeave,
                        unavailableReason = if (!foregroundSupported) R.string.privacy_foreground_requirement else null) { enabled ->
                        changePreference { PrivacyRuntime.setRefreezeOnLeave(it, enabled) }
                    }
                    AnimatedVisibility(foregroundSupported && current.automation.refreezeOnLeave,
                        enter = expandVertically(tween(180)) + fadeIn(tween(160)),
                        exit = fadeOut(tween(100)) + shrinkVertically(tween(140))) {
                        RefreezeDelay(current.automation.delaySeconds) { seconds ->
                            changePreference { PrivacyRuntime.setRefreezeDelay(it, seconds) }
                        }
                    }
                    PrivacySwitch(Icons.Outlined.Lock, R.string.privacy_lockdown_enabled,
                        R.string.privacy_lockdown_summary, lockdownRequested,
                        enabled = !lockdownBusy && !lockdownRequestPending &&
                            PrivacyAutomationPolicy.mayToggleLockdown(Build.VERSION.SDK_INT, lockdownRequested),
                        unavailableReason = if (!firewallSupported) R.string.privacy_firewall_requirement else null,
                        change = ::requestLockdown)
                    PrivacySwitch(Icons.Outlined.ScreenLockPortrait, R.string.privacy_lockdown_screen_off,
                        R.string.privacy_lockdown_screen_off_summary, current.automation.lockdownOnScreenOff,
                        enabled = firewallSupported || current.automation.lockdownOnScreenOff,
                        unavailableReason = if (!firewallSupported) R.string.privacy_firewall_requirement else null) { enabled ->
                        changePreference { PrivacyRuntime.setLockdownOnScreenOff(it, enabled) }
                    }
                    PrivacySwitch(Icons.Outlined.Restore, R.string.privacy_restore_enabled,
                        R.string.privacy_restore_summary, current.restoreFirewall,
                        enabled = current.restorationSupported,
                        unavailableReason = when {
                            !firewallSupported -> R.string.privacy_firewall_requirement
                            !current.restorationSupported -> R.string.privacy_restore_requirement
                            else -> null
                        }) { enabled ->
                        changePreference { check(FirewallPrivacy.setAutomaticRestorationEnabled(it, enabled)) }
                    }
                }
            }
            item("notifications") {
                PrivacySection(R.string.privacy_notifications_title) {
                    PrivacySwitch(Icons.Outlined.NotificationsNone, R.string.privacy_firewall_launch_toast,
                        R.string.privacy_firewall_launch_toast_summary, current.launchToast, enabled = firewallSupported,
                        unavailableReason = if (!firewallSupported) R.string.privacy_firewall_requirement else null) { enabled ->
                        changePreference { FirewallPrivacy.setLaunchToastEnabled(it, enabled) }
                    }
                    PrivacySwitch(Icons.Outlined.VisibilityOff, R.string.privacy_hide_notification_details,
                        R.string.privacy_hide_notification_details_summary, current.hideNotificationDetails,
                        enabled = foregroundSupported,
                        unavailableReason = if (!foregroundSupported) R.string.privacy_notifications_requirement else null) { enabled ->
                        changePreference { FirewallNotificationPrivacy.setHideAppDetails(it, enabled) }
                    }
                }
            }
            item("diagnostics") {
                PrivacySection(R.string.privacy_diagnostics_title) {
                    PrivacySwitch(Icons.Outlined.BugReport, R.string.privacy_record_diagnostics,
                        R.string.privacy_record_diagnostics_summary, current.recordDiagnostics) { enabled ->
                        changePreference { DecisionLog.setEnabled(enabled) }
                    }
                    PrivacySwitch(Icons.Outlined.PrivacyTip, R.string.privacy_diagnostics_enabled,
                        R.string.privacy_diagnostics_summary, current.redactDiagnostics) { enabled ->
                        changePreference { DiagnosticPrivacy.setEnabled(it, enabled) }
                    }
                }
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
        val firewallFrozenApps: Boolean = true,
        val restoreFirewall: Boolean = false,
        val restorationSupported: Boolean = false,
        val launchToast: Boolean = true,
        val hideNotificationDetails: Boolean = false,
        val recordDiagnostics: Boolean = false,
        val redactDiagnostics: Boolean = false
    )
}

@Composable private fun PrivacySection(@StringRes title: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), modifier = Modifier.padding(horizontal = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), content = content)
        }
    }
}

/** One accessible switch per row, with a persistent compact description. */
@Composable private fun PrivacySwitch(icon: ImageVector, @StringRes title: Int, @StringRes summary: Int,
                                     checked: Boolean, enabled: Boolean = true,
                                     @StringRes unavailableReason: Int? = null, change: (Boolean) -> Unit) {
    val label = stringResource(title)
    val dependency = unavailableReason?.let { stringResource(R.string.privacy_state_waiting, stringResource(it)) }
    val textColor = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.65f) }
    val tint by animateColorAsState(when {
        !enabled -> textColor
        checked -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }, tween(160), label = "Privacy control")
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)
        .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .semantics(mergeDescendants = true) { if (!enabled && dependency != null) stateDescription = dependency }
        .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = tint)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = textColor, style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(summary), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (unavailableReason != null) {
                Text(stringResource(unavailableReason), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled,
            modifier = Modifier.clearAndSetSemantics { })
    }
}

/** Valid values save immediately; incomplete or out-of-range input never changes the saved delay. */
@Composable private fun RefreezeDelay(seconds: Int, save: (Int) -> Unit) {
    var text by rememberSaveable(seconds) { mutableStateOf(seconds.toString()) }
    val focus = LocalFocusManager.current
    val valid = PrivacyAutomationPolicy.parseDelay(text) != null
    Column(Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.privacy_refreeze_delay),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(value = text, modifier = Modifier.fillMaxWidth(),
            onValueChange = { value ->
                text = value
                PrivacyAutomationPolicy.parseDelay(value)?.let { if (it != seconds) save(it) }
            },
            label = { Text(stringResource(R.string.privacy_refreeze_delay_input)) },
            isError = text.isNotEmpty() && !valid, singleLine = true,
            supportingText = if (text.isNotEmpty() && !valid) {
                { Text(stringResource(R.string.privacy_delay_range)) }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                if (!valid) text = seconds.toString()
                focus.clearFocus()
            }))
    }
}
