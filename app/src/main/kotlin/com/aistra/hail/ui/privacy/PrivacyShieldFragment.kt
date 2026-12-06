package com.aistra.hail.ui.privacy

import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.aistra.hail.R
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.privacy.FirewallPrivacy
import com.aistra.hail.firewall.privacy.FirewallPrivacySnapshot
import com.aistra.hail.firewall.privacy.FirewallToastCoverage
import com.aistra.hail.privacy.PrivacyAccessState
import com.aistra.hail.privacy.PrivacyAppAudit
import com.aistra.hail.privacy.PrivacyAuditRepository
import com.aistra.hail.privacy.PrivacyAuditSnapshot
import com.aistra.hail.privacy.PrivacyCapability
import com.aistra.hail.privacy.PrivacyReadState
import com.aistra.hail.privacy.PrivacySettings
import com.aistra.hail.privacy.PrivacySettingsDestination
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.theme.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Read-only access reviews plus the existing Hail-owned freeze and firewall controls. */
class PrivacyShieldFragment : MainFragment() {
    private lateinit var repository: PrivacyAuditRepository
    private var audit by mutableStateOf<PrivacyAuditSnapshot?>(null)
    private var firewall by mutableStateOf<FirewallPrivacySnapshot?>(null)
    private var loading by mutableStateOf(false)
    private var failed by mutableStateOf(false)
    private var firewallFailed by mutableStateOf(false)
    private var refreshJob: Job? = null
    private var firewallRefreshJob: Job? = null
    private var refreshGeneration = 0L
    private var firewallGeneration = 0L
    private var returningFromSettings = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repository = PrivacyAuditRepository(requireContext().applicationContext)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onBackground
                    ) {
                        ShieldScreen()
                    }
                }
            }
        }

    override fun onStart() {
        super.onStart()
        repository.startObservingPackages {
            if (isResumed) refresh(force = true, coalesce = true)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh(force = returningFromSettings)
        returningFromSettings = false
    }

    override fun onStop() {
        refreshGeneration++
        refreshJob?.cancel()
        refreshJob = null
        firewallGeneration++
        firewallRefreshJob?.cancel()
        firewallRefreshJob = null
        loading = false
        repository.stopObservingPackages()
        super.onStop()
    }

    override fun onDestroy() {
        repository.close()
        super.onDestroy()
    }

    private fun refresh(force: Boolean = false, coalesce: Boolean = false) {
        val generation = ++refreshGeneration
        val context = requireContext().applicationContext
        refreshJob?.cancel()
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            if (coalesce) delay(250)
            loading = true
            failed = false
            try {
                audit = repository.snapshot(forceRefresh = force)
                readFirewall(context)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // No package inventory or exception text is written into a diagnostic history.
                failed = true
            } finally {
                if (generation == refreshGeneration) loading = false
            }
        }
    }

    private fun openSettings(destination: PrivacySettingsDestination, packageName: String? = null) {
        returningFromSettings = true
        if (!PrivacySettings.open(requireContext(), destination, packageName)) {
            returningFromSettings = false
            Toast.makeText(requireContext(), R.string.privacy_settings_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshFirewall() {
        // Preference/receipt reads only; never run a network operation on the UI thread.
        val context = requireContext().applicationContext
        firewallRefreshJob?.cancel()
        firewallRefreshJob = viewLifecycleOwner.lifecycleScope.launch {
            readFirewall(context)
        }
    }

    private suspend fun readFirewall(context: android.content.Context) {
        val generation = ++firewallGeneration
        try {
            val state = withContext(Dispatchers.IO) { FirewallPrivacy.snapshot(context) }
            if (generation == firewallGeneration) {
                firewall = state
                firewallFailed = false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (generation == firewallGeneration) {
                firewall = null
                firewallFailed = true
            }
        }
    }

    @Composable
    private fun ShieldScreen() {
        var auditor by rememberSaveable { mutableStateOf(false) }
        var filter by rememberSaveable { mutableStateOf("findings") }
        var query by rememberSaveable { mutableStateOf("") }
        val listState = rememberLazyListState()
        val screenScope = rememberCoroutineScope()
        val snapshot = audit
        fun showAudit(capability: PrivacyCapability? = null) {
            filter = capability?.name ?: "findings"
            query = ""
            auditor = true
            screenScope.launch { listState.scrollToItem(0) }
        }
        fun showOverview() {
            auditor = false
            screenScope.launch { listState.scrollToItem(0) }
        }
        BackHandler(enabled = auditor) { showOverview() }

        LazyColumn(modifier = Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "intro") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.privacy_shield_subtitle), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.privacy_permission_boundary), style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showOverview() }) { Text(stringResource(R.string.privacy_overview)) }
                        TextButton(onClick = { showAudit() }) { Text(stringResource(R.string.privacy_auditor)) }
                    }
                    if (snapshot != null) {
                        Text(if (snapshot.installedPackageCount == null) stringResource(R.string.privacy_app_count_unknown)
                        else stringResource(R.string.privacy_audit_totals, snapshot.installedPackageCount, snapshot.appsWithFindings.size),
                            style = MaterialTheme.typography.labelLarge)
                        if (snapshot.issues.isNotEmpty() || snapshot.inventoryState != PrivacyReadState.AVAILABLE) {
                            Text(stringResource(R.string.privacy_audit_partial), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (failed) Text(stringResource(R.string.privacy_audit_failed), color = MaterialTheme.colorScheme.error)
                    if (loading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.privacy_audit_loading), style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = { refresh(force = true) }, enabled = !loading) {
                        Text(stringResource(R.string.privacy_refresh))
                    }
                }
            }
            if (auditor) {
                item(key = "audit_filters") {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.privacy_audit_scope), style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                            modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.privacy_search)) })
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = filter == "findings", onClick = { filter = "findings" },
                                label = { Text(stringResource(R.string.privacy_all)) })
                            FilterChip(selected = filter == "all", onClick = { filter = "all" },
                                label = { Text(stringResource(R.string.privacy_all_apps)) })
                            PrivacyCapability.entries.forEach { capability ->
                                FilterChip(selected = filter == capability.name, onClick = { filter = capability.name },
                                    label = { Text(stringResource(capability.label())) })
                            }
                        }
                    }
                }
                val visible = snapshot?.apps.orEmpty().filter { entry ->
                    (filter == "all" || (filter == "findings" && entry.capabilities.isNotEmpty()) ||
                        entry.capabilities.any { it.name == filter }) &&
                        (entry.label.contains(query, ignoreCase = true) || entry.packageName.contains(query, ignoreCase = true))
                }
                if (visible.isEmpty() && !loading && !failed && snapshot?.inventoryState == PrivacyReadState.AVAILABLE) {
                    item(key = "empty") { Text(stringResource(R.string.privacy_audit_empty), Modifier.padding(16.dp)) }
                }
                items(visible, key = { "package:${it.packageName}" }) { entry -> AuditAppCard(entry) }
            } else {
                item(key = "standard") { Section(R.string.privacy_level_one, R.string.privacy_level_one_summary) }
                item(key = "discovery") {
                    FeatureCard(R.string.privacy_discovery, R.string.privacy_discovery_summary) {
                        Action(R.string.privacy_inspect_inventory) { showAudit(PrivacyCapability.APP_INVENTORY) }
                    }
                }
                item(key = "usage") {
                    FeatureCard(R.string.privacy_usage, R.string.privacy_usage_summary) {
                        Action(R.string.privacy_review_usage) { openSettings(PrivacySettingsDestination.USAGE_ACCESS) }
                        Action(R.string.privacy_show_findings) { showAudit(PrivacyCapability.USAGE_ACCESS) }
                    }
                }
                item(key = "launch_tracking") {
                    FeatureCard(R.string.privacy_launch_tracking, R.string.privacy_launch_tracking_summary) {
                        Action(R.string.privacy_review_usage) { openSettings(PrivacySettingsDestination.USAGE_ACCESS) }
                        Action(R.string.privacy_review_accessibility) { openSettings(PrivacySettingsDestination.ACCESSIBILITY) }
                    }
                }
                item(key = "background") {
                    FeatureCard(R.string.privacy_background, R.string.privacy_background_summary) {
                        Text(stringResource(R.string.privacy_background_state, HailData.checkedList.size,
                            stringResource(if (HailData.autoFreezeAfterLock) R.string.privacy_on else R.string.privacy_off)),
                            style = MaterialTheme.typography.labelLarge)
                        Action(R.string.privacy_manage_frozen) { findNavController().navigate(R.id.nav_home) }
                        Action(R.string.privacy_freeze_settings) { findNavController().navigate(R.id.nav_settings) }
                    }
                }
                item(key = "accessibility") {
                    FeatureCard(R.string.privacy_accessibility, R.string.privacy_accessibility_summary) {
                        Action(R.string.privacy_review_accessibility) { openSettings(PrivacySettingsDestination.ACCESSIBILITY) }
                        Action(R.string.privacy_show_findings) { showAudit(PrivacyCapability.ACCESSIBILITY_SERVICE) }
                    }
                }
                item(key = "notification_access") {
                    FeatureCard(R.string.privacy_notifications, R.string.privacy_notifications_summary) {
                        Action(R.string.privacy_review_notifications) { openSettings(PrivacySettingsDestination.NOTIFICATION_ACCESS) }
                        Action(R.string.privacy_show_findings) { showAudit(PrivacyCapability.NOTIFICATION_LISTENER) }
                    }
                }
                item(key = "network") { NetworkCard() }
                item(key = "launch_toast") { LaunchToastCard() }
                item(key = "restoration") { RestorationCard() }
                item(key = "isolation_level") { Section(R.string.privacy_level_two, null) }
                item(key = "isolation") {
                    FeatureCard(R.string.privacy_isolation,
                        if (Build.VERSION.SDK_INT >= 35) R.string.privacy_private_space_summary else R.string.privacy_private_space_older) {
                        snapshot?.profiles?.let { profiles ->
                            if (profiles.accessibleProfileCount == null) Text(stringResource(R.string.privacy_profiles_unavailable))
                            else Text(stringResource(R.string.privacy_profile_count, profiles.accessibleProfileCount,
                                stringResource(when (profiles.currentProfileIsManaged) {
                                    true -> R.string.privacy_profile_managed
                                    false -> R.string.privacy_profile_personal
                                    null -> R.string.privacy_profile_unknown
                                })), style = MaterialTheme.typography.labelLarge)
                        }
                        Text(stringResource(R.string.privacy_profile_visibility), style = MaterialTheme.typography.bodySmall)
                        if (Build.VERSION.SDK_INT >= 35) {
                            Action(R.string.privacy_open_private_space) { openSettings(PrivacySettingsDestination.PRIVATE_SPACE) }
                        }
                        Text(stringResource(R.string.privacy_work_profile_summary))
                        Action(R.string.privacy_open_work_profile) { openSettings(PrivacySettingsDestination.WORK_PROFILE) }
                    }
                }
                item(key = "android_telemetry") {
                    FeatureCard(R.string.privacy_android_telemetry, R.string.privacy_android_telemetry_summary) {
                        Action(R.string.privacy_open_system_privacy) { openSettings(PrivacySettingsDestination.SYSTEM_PRIVACY) }
                    }
                }
                item(key = "performance") { FeatureCard(R.string.privacy_performance, R.string.privacy_performance_summary) {} }
                item(key = "os_level") { Section(R.string.privacy_level_three, R.string.privacy_level_three_summary) }
            }
            item(key = "bottom_space") { Column(Modifier.padding(bottom = 16.dp)) {} }
        }
    }

    @Composable
    private fun NetworkCard() = FeatureCard(R.string.privacy_telemetry, R.string.privacy_telemetry_summary) {
        val state = firewall
        if (Build.VERSION.SDK_INT < 30 || state?.supported == false) {
            Text(stringResource(R.string.privacy_firewall_unavailable))
        } else {
            if (firewallFailed) Text(stringResource(R.string.privacy_firewall_state_unavailable))
            if (state != null) {
                Text(stringResource(R.string.privacy_firewall_state, state.knownVerifiedBlocks, state.pendingRestorations),
                    style = MaterialTheme.typography.labelLarge)
                Text(stringResource(if (state.manualRequested) R.string.privacy_firewall_requested else R.string.privacy_firewall_not_requested))
                Text(stringResource(R.string.privacy_firewall_evidence), style = MaterialTheme.typography.bodySmall)
            }
            Action(R.string.privacy_manage_firewall) { findNavController().navigate(R.id.nav_firewall) }
        }
    }

    @Composable
    private fun LaunchToastCard() = FeatureCard(R.string.privacy_firewall_launch_toast, R.string.privacy_firewall_launch_toast_summary) {
        val state = firewall
        if (Build.VERSION.SDK_INT >= 30 && state != null && state.supported) {
            SwitchLine(R.string.privacy_firewall_launch_toast, state.launchToastEnabled) { enabled ->
                FirewallPrivacy.setLaunchToastEnabled(requireContext(), enabled)
                refreshFirewall()
            }
            Text(stringResource(when (state.toastCoverage) {
                FirewallToastCoverage.DISABLED -> R.string.privacy_toast_disabled
                FirewallToastCoverage.HAIL_LAUNCHES_ONLY -> R.string.privacy_toast_hail_only
                FirewallToastCoverage.OBSERVED_LAUNCHES -> R.string.privacy_toast_observed
            }), style = MaterialTheme.typography.bodySmall)
        } else if (Build.VERSION.SDK_INT < 30) Text(stringResource(R.string.privacy_firewall_unavailable))
    }

    @Composable
    private fun RestorationCard() = FeatureCard(R.string.privacy_restoration, R.string.privacy_restoration_summary) {
        val state = firewall
        if (state?.supported == true) {
            if (state.automaticRestorationSupported) {
                SwitchLine(R.string.privacy_restore_enabled, state.automaticRestorationEnabled) { enabled ->
                    if (!FirewallPrivacy.setAutomaticRestorationEnabled(requireContext(), enabled)) {
                        Toast.makeText(requireContext(), R.string.privacy_restore_unavailable, Toast.LENGTH_SHORT).show()
                    }
                    refreshFirewall()
                }
            } else Text(stringResource(R.string.privacy_restore_unavailable))
            Action(R.string.privacy_restore_now) {
                com.aistra.hail.HailApp.app.recheckSavedProtection()
                Toast.makeText(requireContext(), R.string.privacy_restore_queued, Toast.LENGTH_SHORT).show()
                refreshFirewall()
            }
        } else if (Build.VERSION.SDK_INT < 30) Text(stringResource(R.string.privacy_firewall_unavailable))
        Text(stringResource(R.string.privacy_restore_permissions), style = MaterialTheme.typography.bodySmall)
    }

    @Composable
    private fun AuditAppCard(entry: PrivacyAppAudit) {
        var expanded by rememberSaveable(entry.packageName) { mutableStateOf(false) }
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.label, style = MaterialTheme.typography.titleMedium)
                Text(entry.packageName, style = MaterialTheme.typography.bodySmall)
                if (entry.isHail) Text(stringResource(R.string.privacy_hail_self), color = MaterialTheme.colorScheme.primary)
                else if (entry.isSystem) Text(stringResource(R.string.privacy_system_app), style = MaterialTheme.typography.labelMedium)
                entry.capabilities.forEach { capability ->
                    val access = when (capability) {
                        PrivacyCapability.USAGE_ACCESS -> entry.usageAccess
                        PrivacyCapability.ACCESSIBILITY_SERVICE -> entry.accessibilityAccess
                        PrivacyCapability.NOTIFICATION_LISTENER -> entry.notificationAccess
                        else -> PrivacyAccessState.DECLARED_UNKNOWN
                    }
                    val detail = if (capability == PrivacyCapability.APP_INVENTORY)
                        R.string.privacy_inventory_normal_permission else access.label()
                    Text(stringResource(capability.label()) + " · " + stringResource(detail),
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (entry.capabilities.isEmpty()) Text(stringResource(R.string.privacy_no_capabilities))
                TextButton(onClick = { expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.privacy_collapse else R.string.privacy_expand))
                }
                if (expanded) {
                    Action(R.string.privacy_app_details) { openSettings(PrivacySettingsDestination.APP_DETAILS, entry.packageName) }
                    if (PrivacyCapability.USAGE_ACCESS in entry.capabilities) {
                        Action(R.string.privacy_review_usage) { openSettings(PrivacySettingsDestination.USAGE_ACCESS) }
                    }
                    if (PrivacyCapability.ACCESSIBILITY_SERVICE in entry.capabilities) {
                        Action(R.string.privacy_review_accessibility) { openSettings(PrivacySettingsDestination.ACCESSIBILITY) }
                    }
                    if (PrivacyCapability.NOTIFICATION_LISTENER in entry.capabilities) {
                        Action(R.string.privacy_review_notifications) { openSettings(PrivacySettingsDestination.NOTIFICATION_ACCESS) }
                    }
                }
            }
        }
    }

    @Composable
    private fun Section(title: Int, body: Int?) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
            if (body != null) Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
        }
    }

    @Composable
    private fun FeatureCard(title: Int, body: Int, content: @Composable ColumnScope.() -> Unit) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
                content()
            }
        }
    }

    @Composable
    private fun Action(label: Int, onClick: () -> Unit) {
        TextButton(onClick = onClick) { Text(stringResource(label)) }
    }

    @Composable
    private fun SwitchLine(label: Int, checked: Boolean, change: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = change).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(label), Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}

private fun PrivacyCapability.label(): Int = when (this) {
    PrivacyCapability.APP_INVENTORY -> R.string.privacy_cap_inventory
    PrivacyCapability.USAGE_ACCESS -> R.string.privacy_cap_usage
    PrivacyCapability.ACCESSIBILITY_SERVICE -> R.string.privacy_cap_accessibility
    PrivacyCapability.NOTIFICATION_LISTENER -> R.string.privacy_cap_notifications
    PrivacyCapability.CROSS_PROFILE_ACCESS -> R.string.privacy_cap_cross_profile
    PrivacyCapability.RUNNING_APP_OBSERVATION -> R.string.privacy_cap_running
}

private fun PrivacyAccessState.label(): Int = when (this) {
    PrivacyAccessState.NOT_DECLARED -> R.string.privacy_access_not_declared
    PrivacyAccessState.DECLARED_UNKNOWN -> R.string.privacy_access_declared
    PrivacyAccessState.ENABLED -> R.string.privacy_access_enabled
    PrivacyAccessState.NOT_ENABLED -> R.string.privacy_access_disabled
    PrivacyAccessState.UNKNOWN -> R.string.privacy_access_unknown
}
