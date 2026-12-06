package com.aistra.hail.ui.privacy

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.aistra.hail.HailApp
import com.aistra.hail.R
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.privacy.FirewallPrivacy
import com.aistra.hail.firewall.privacy.FirewallPrivacySnapshot
import com.aistra.hail.firewall.privacy.FirewallToastCoverage
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.privacy.PrivacyEnforcementPolicy
import com.aistra.hail.firewall.privacy.ProtectionSnapshot
import com.aistra.hail.firewall.privacy.ProtectionStatus
import com.aistra.hail.privacy.AndroidProfileBridge
import com.aistra.hail.privacy.AndroidProfileSnapshot
import com.aistra.hail.privacy.PrivacyAutomationSettings
import com.aistra.hail.privacy.PrivacyAutomationSnapshot
import com.aistra.hail.privacy.PrivacyLockdownWidget
import com.aistra.hail.privacy.PrivacyRuntime
import com.aistra.hail.privacy.PrivacySettings
import com.aistra.hail.privacy.PrivacySettingsDestination
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.theme.AppTheme
import com.aistra.hail.utils.DiagnosticPrivacy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Selected protection controls and evidence. This screen never inventories app permissions. */
class PrivacyShieldFragment : MainFragment() {
    private var protection by mutableStateOf<ProtectionSnapshot?>(null)
    private var firewall by mutableStateOf<FirewallPrivacySnapshot?>(null)
    private var automation by mutableStateOf<PrivacyAutomationSnapshot?>(null)
    private var automationSettings by mutableStateOf<PrivacyAutomationSettings?>(null)
    private var profiles by mutableStateOf<AndroidProfileSnapshot?>(null)
    private var loading by mutableStateOf(false)
    private var actionRunning by mutableStateOf(false)
    private var failure by mutableStateOf<String?>(null)
    private var redactDiagnostics by mutableStateOf(false)
    private var refreshJob: Job? = null
    private var refreshGeneration = 0L
    private var evidenceExpiry: Job? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onBackground) { ProtectionScreen() }
                }
            }
        }
    override fun onViewCreated(view: View, state: Bundle?) {
        super.onViewCreated(view, state)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { PrivacyRuntime.state.collect { automation = it } }
                launch { AppManager.changes.collect { refresh() } }
                launch { PrivacyEnforcementCoordinator.changes.collect { refresh() } }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        PrivacyRuntime.refreshState(requireContext().applicationContext)
        refresh()
    }
    override fun onStop() {
        refreshGeneration++
        refreshJob?.cancel()
        refreshJob = null
        evidenceExpiry?.cancel()
        evidenceExpiry = null
        loading = false
        super.onStop()
    }

    private fun refresh() {
        if (view == null) return
        refreshJob?.cancel()
        val generation = ++refreshGeneration
        val context = requireContext().applicationContext
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            loading = true
            try {
                val next = withContext(Dispatchers.IO) {
                    DashboardRead(PrivacyEnforcementCoordinator.snapshot(context), FirewallPrivacy.snapshot(context),
                        PrivacyRuntime.settings(context), AndroidProfileBridge.snapshot(context), DiagnosticPrivacy.enabled(context))
                }
                if (generation == refreshGeneration) {
                    protection = next.protection
                    scheduleEvidenceExpiry(next.protection.checkedAtElapsedRealtime)
                    firewall = next.firewall
                    automationSettings = next.automation
                    profiles = next.profiles
                    redactDiagnostics = next.redactDiagnostics
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == refreshGeneration) failure = getString(R.string.privacy_action_failed)
            } finally {
                if (generation == refreshGeneration) loading = false
            }
        }
    }
    private fun scheduleEvidenceExpiry(observedAt: Long?) {
        evidenceExpiry?.cancel()
        evidenceExpiry = null
        if (observedAt == null) return
        // One expiry wake-up invalidates the receipt. It does not poll or verify network rules.
        val remaining = (observedAt + PrivacyEnforcementPolicy.EVIDENCE_TTL_MS + 1 -
            SystemClock.elapsedRealtime()).coerceAtLeast(1)
        evidenceExpiry = viewLifecycleOwner.lifecycleScope.launch {
            delay(remaining)
            if (viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) refresh()
        }
    }
    private fun runAction(action: suspend (Context) -> Unit) {
        if (actionRunning || view == null) return
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            actionRunning = true
            failure = null
            try {
                withContext(Dispatchers.IO) { action(context) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IllegalArgumentException) {
                failure = error.message?.take(240) ?: context.getString(R.string.privacy_action_failed)
            } catch (error: IllegalStateException) {
                failure = error.message?.take(240) ?: context.getString(R.string.privacy_action_failed)
            } catch (_: Exception) {
                failure = context.getString(R.string.privacy_action_failed)
            } finally {
                actionRunning = false
                refresh()
            }
        }
    }
    private fun openSettings(destination: PrivacySettingsDestination) {
        if (!PrivacySettings.open(requireContext(), destination)) {
            Toast.makeText(requireContext(), R.string.privacy_settings_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    @Composable private fun ProtectionScreen() {
        val listState = rememberLazyListState()
        LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("intro") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.privacy_shield_subtitle), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.privacy_permission_boundary), style = MaterialTheme.typography.bodyMedium)
                    if (loading || actionRunning) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(if (actionRunning) R.string.privacy_working else R.string.privacy_loading))
                    }
                    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    PrivacyAction(R.string.privacy_refresh, !actionRunning) { refresh() }
                }
            }
            item("verification") { VerificationCard() }
            item("launch") { LaunchCard() }
            item("background") { BackgroundCard() }
            item("lockdown") { LockdownCard() }
            item("private_dns") { PrivateDnsCard() }
            item("restoration") { RestorationCard() }
            item("toast") { ToastCard() }
            item("diagnostics") {
                PrivacyCard(R.string.privacy_diagnostics_title, R.string.privacy_diagnostics_summary) {
                    PrivacySwitch(R.string.privacy_diagnostics_enabled, redactDiagnostics, !actionRunning) { enabled ->
                        runAction { DiagnosticPrivacy.setEnabled(it, enabled) }
                    }
                }
            }
            item("profiles") { ProfileCard() }
            item("limits") {
                PrivacyCard(R.string.privacy_limits_title, R.string.privacy_limits_summary) {
                    Text(stringResource(R.string.privacy_data_minimization), style = MaterialTheme.typography.bodySmall)
                    PrivacyAction(R.string.privacy_open_system_privacy) { openSettings(PrivacySettingsDestination.SYSTEM_PRIVACY) }
                }
            }
            item("bottom_space") { Column(Modifier.padding(bottom = 16.dp)) {} }
        }
    }
    @Composable private fun VerificationCard() = PrivacyCard(R.string.privacy_status_title, R.string.privacy_status_summary) {
        val state = protection
        if (Build.VERSION.SDK_INT < 33) Text(stringResource(R.string.privacy_firewall_unavailable))
        else if (state != null) {
            Text(stringResource(when (state.status) {
                ProtectionStatus.UNVERIFIED -> R.string.privacy_status_unverified
                ProtectionStatus.VERIFIED -> R.string.privacy_status_verified
                ProtectionStatus.PARTIAL -> R.string.privacy_status_partial
                ProtectionStatus.UNAVAILABLE -> R.string.privacy_status_unavailable
                ProtectionStatus.INACTIVE -> R.string.privacy_status_inactive
            }), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.privacy_status_counts, state.requestedCount, state.verifiedCount, state.failedCount, state.pendingCount))
            if (state.detail.isNotBlank()) Text(state.detail, style = MaterialTheme.typography.bodySmall)
            val checked = state.checkedAtElapsedRealtime
            Text(if (checked != null) stringResource(R.string.privacy_checked_ago,
                ((SystemClock.elapsedRealtime() - checked).coerceAtLeast(0) / 1000))
            else stringResource(R.string.privacy_no_evidence), style = MaterialTheme.typography.bodySmall)
            PrivacyAction(R.string.privacy_verify_now, !actionRunning) { runAction { PrivacyEnforcementCoordinator.verifyNow(it) } }
            PrivacyAction(R.string.privacy_manage_firewall) { findNavController().navigate(R.id.nav_firewall) }
        } else Text(stringResource(R.string.privacy_no_evidence))
    }
    @Composable private fun LaunchCard() = PrivacyCard(R.string.privacy_launch_title, R.string.privacy_launch_summary) {
        if (Build.VERSION.SDK_INT < 33) Text(stringResource(R.string.privacy_firewall_unavailable))
        else protection?.let { state ->
            PrivacySwitch(R.string.privacy_guard_enabled, state.launchGuardEnabled, !actionRunning) { enabled ->
                // Admit preference-only changes immediately. The setter invalidates evidence;
                // refresh the memory snapshot without waiting for cancellable background work.
                val context = requireContext().applicationContext
                PrivacyEnforcementCoordinator.setLaunchGuardEnabled(context, enabled)
                protection = PrivacyEnforcementCoordinator.snapshot(context)
                refresh()
            }
            PrivacySwitch(R.string.privacy_guard_strict, state.strictLaunch, !actionRunning && state.launchGuardEnabled) { enabled ->
                val context = requireContext().applicationContext
                PrivacyEnforcementCoordinator.setStrictLaunch(context, enabled)
                protection = PrivacyEnforcementCoordinator.snapshot(context)
                refresh()
            }
        }
        Text(stringResource(R.string.privacy_launch_limits), style = MaterialTheme.typography.bodySmall)
    }
    @Composable private fun BackgroundCard() = PrivacyCard(R.string.privacy_background, R.string.privacy_background_summary) {
        Text(stringResource(R.string.privacy_background_state, HailData.checkedList.size,
            stringResource(if (HailData.autoFreezeAfterLock) R.string.privacy_on else R.string.privacy_off)))
        automationSettings?.let { settings ->
            PrivacySwitch(R.string.privacy_refreeze_enabled, settings.refreezeOnLeave, !actionRunning) { enabled ->
                runAction { PrivacyRuntime.setRefreezeOnLeave(it, enabled) }
            }
            var delay by rememberSaveable(settings.delaySeconds) { mutableStateOf(settings.delaySeconds.toString()) }
            var invalidDelay by rememberSaveable { mutableStateOf(false) }
            OutlinedTextField(delay, onValueChange = { delay = it.take(3); invalidDelay = false },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.privacy_refreeze_delay)) }, enabled = !actionRunning, isError = invalidDelay)
            if (invalidDelay) Text(stringResource(R.string.privacy_refreeze_delay_invalid), color = MaterialTheme.colorScheme.error)
            PrivacyAction(R.string.privacy_save, !actionRunning) {
                val seconds = delay.toIntOrNull()
                if (seconds == null || seconds !in 1..300) invalidDelay = true
                else runAction { PrivacyRuntime.setRefreezeDelay(it, seconds) }
            }
            if (settings.refreezeOnLeave) Text(stringResource(if (automation?.refreezeObserverActive == true)
                R.string.privacy_observer_active else R.string.privacy_observer_unavailable), style = MaterialTheme.typography.bodySmall)
        }
        PrivacyAction(R.string.privacy_manage_frozen) { findNavController().navigate(R.id.nav_home) }
        PrivacyAction(R.string.privacy_freeze_settings) { findNavController().navigate(R.id.nav_settings) }
    }
    @Composable private fun LockdownCard() = PrivacyCard(R.string.privacy_lockdown, R.string.privacy_lockdown_summary) {
        automation?.let { state ->
            Text(stringResource(R.string.privacy_lockdown_state, state.lockdownApplied, state.pending))
            state.message?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            PrivacyAction(if (state.lockdownRequested) R.string.privacy_lockdown_release else R.string.privacy_lockdown_enable,
                !state.busy && !actionRunning) {
                if (state.lockdownRequested) PrivacyRuntime.requestReleaseLockdown(requireContext().applicationContext)
                else PrivacyRuntime.requestActivateLockdown(requireContext().applicationContext)
            }
        }
        automationSettings?.let { settings ->
            PrivacySwitch(R.string.privacy_lockdown_screen_off, settings.lockdownOnScreenOff, !actionRunning) { enabled ->
                runAction { PrivacyRuntime.setLockdownOnScreenOff(it, enabled) }
            }
        }
        PrivacyAction(R.string.privacy_lockdown_widget) { PrivacyLockdownWidget.requestPin(requireContext()) }
        Text(stringResource(R.string.privacy_lockdown_note), style = MaterialTheme.typography.bodySmall)
    }
    @Composable private fun RestorationCard() = PrivacyCard(R.string.privacy_restoration, R.string.privacy_restoration_summary) {
        firewall?.let { state ->
            if (state.supported) {
                if (state.automaticRestorationSupported) PrivacySwitch(R.string.privacy_restore_enabled,
                    state.automaticRestorationEnabled, !actionRunning) { enabled ->
                    runAction { context -> check(FirewallPrivacy.setAutomaticRestorationEnabled(context, enabled)) {
                        context.getString(R.string.privacy_restore_unavailable) } }
                } else Text(stringResource(R.string.privacy_restore_unavailable))
                Text(stringResource(R.string.privacy_restore_pending, state.pendingRestorations))
                PrivacyAction(R.string.privacy_restore_now, !actionRunning) {
                    HailApp.app.recheckSavedProtection()
                    refresh()
                }
            } else Text(stringResource(R.string.privacy_firewall_unavailable))
        }
        Text(stringResource(R.string.privacy_restore_permissions), style = MaterialTheme.typography.bodySmall)
    }
    @Composable private fun ToastCard() = PrivacyCard(R.string.privacy_firewall_launch_toast, R.string.privacy_firewall_launch_toast_summary) {
        firewall?.takeIf { it.supported }?.let { state ->
            PrivacySwitch(R.string.privacy_firewall_launch_toast, state.launchToastEnabled, !actionRunning) { enabled ->
                runAction { FirewallPrivacy.setLaunchToastEnabled(it, enabled) }
            }
            Text(stringResource(when (state.toastCoverage) {
                FirewallToastCoverage.DISABLED -> R.string.privacy_toast_disabled
                FirewallToastCoverage.HAIL_LAUNCHES_ONLY -> R.string.privacy_toast_hail_only
                FirewallToastCoverage.OBSERVED_LAUNCHES -> R.string.privacy_toast_observed
            }), style = MaterialTheme.typography.bodySmall)
        }
    }
    @Composable private fun PrivateDnsCard() = PrivacyCard(R.string.privacy_private_dns_title,
        R.string.privacy_private_dns_summary) {
        Text(stringResource(R.string.privacy_private_dns_managed), style = MaterialTheme.typography.titleMedium)
        if (Build.VERSION.SDK_INT >= 28) {
            Text(stringResource(R.string.privacy_private_dns_instructions), style = MaterialTheme.typography.bodySmall)
            PrivacyAction(R.string.privacy_open_network_settings) { openSettings(PrivacySettingsDestination.PRIVATE_DNS) }
        } else Text(stringResource(R.string.privacy_private_dns_older))
        Text(stringResource(R.string.privacy_dns_filtering_scope), style = MaterialTheme.typography.bodySmall)
    }
    @Composable private fun ProfileCard() = PrivacyCard(R.string.privacy_isolation,
        if (Build.VERSION.SDK_INT >= 35) R.string.privacy_private_space_summary else R.string.privacy_private_space_older) {
        val profile = profiles
        if (profile?.accessibleProfileCount == null) Text(stringResource(R.string.privacy_profiles_unavailable))
        else Text(stringResource(R.string.privacy_profile_count, profile.accessibleProfileCount,
            stringResource(when (profile.currentProfileManaged) {
                true -> R.string.privacy_profile_managed
                false -> R.string.privacy_profile_personal
                null -> R.string.privacy_profile_unknown
            })))
        Text(stringResource(R.string.privacy_profile_visibility), style = MaterialTheme.typography.bodySmall)
        if (Build.VERSION.SDK_INT >= 35) PrivacyAction(R.string.privacy_open_private_space) { openSettings(PrivacySettingsDestination.PRIVATE_SPACE) }
        Text(stringResource(R.string.privacy_work_profile_summary))
        PrivacyAction(R.string.privacy_open_work_profile) { openSettings(PrivacySettingsDestination.WORK_PROFILE) }
    }
    private data class DashboardRead(val protection: ProtectionSnapshot, val firewall: FirewallPrivacySnapshot,
        val automation: PrivacyAutomationSettings, val profiles: AndroidProfileSnapshot, val redactDiagnostics: Boolean)
}

@Composable internal fun PrivacyCard(title: Int, body: Int, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}
@Composable internal fun PrivacyAction(label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) { Text(stringResource(label)) }
}
@Composable internal fun PrivacySwitch(label: Int, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}
