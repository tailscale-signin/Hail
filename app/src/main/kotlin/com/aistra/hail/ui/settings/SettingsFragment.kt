package com.aistra.hail.ui.settings

import android.Manifest.permission.CHANGE_COMPONENT_ENABLED_STATE
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.Shortcut
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.fragment.app.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.ModeRequests
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.theme.AppTheme
import com.aistra.hail.utils.*
import com.aistra.hail.ui.PrivateDialogBuilder
import com.aistra.hail.widget.AllAppsWidget
import com.aistra.hail.shortcut.ShortcutBatchActivity
import com.aistra.hail.shortcut.ShortcutPinAccessibilityService
import androidx.lifecycle.LifecycleEventObserver
import com.google.android.material.textview.MaterialTextView
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.zhanghai.compose.preference.*

class SettingsFragment : MainFragment(), MenuProvider {
    private val backups: BackupViewModel by viewModels()
    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let { uri -> backups.open(uri, restore = false) }
    }
    private val loadBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> backups.open(uri, restore = true) }
    }

    private val saveDebugLog = registerForActivityResult(ActivityResultContracts.CreateDocument("application/x-ndjson")) { uri ->
        if (uri != null) app.exportDebugLog(uri)
    }

    private val savePreviewEvidence = registerForActivityResult(ActivityResultContracts.CreateDocument("application/x-ndjson")) { uri ->
        if (uri != null) app.exportDebugLog(uri, powerOnly = true)
    }

    private val requests = ModeRequests()
    private val requestPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        requests.finishIsland(it)
    }
    private var modePermissionJob: Job? = null
    private var homeSurfaceRepairJob: Job? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    ProvidePreferenceLocals {
                        SettingsScreen()
                    }
                }
            }
        }
    }

    @Composable
    private fun SettingsScreen() {
        BackupDialog()
        val shortcutAssistantEnabled = remember {
            mutableStateOf(ShortcutPinAccessibilityService.isEnabled(requireContext()))
        }
        val usageAccessGranted = remember { mutableStateOf(HSystem.checkOpUsageStats(requireContext())) }
        val repairMessage = remember { mutableStateOf(R.string.home_surfaces_repair_summary) }
        val showLauncherRestoreHelp = remember { mutableStateOf(false) }
        DisposableEffect(viewLifecycleOwner) {
            val lifecycle = viewLifecycleOwner.lifecycle
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    shortcutAssistantEnabled.value = ShortcutPinAccessibilityService.isEnabled(requireContext())
                    usageAccessGranted.value = HSystem.checkOpUsageStats(requireContext())
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        val autoFreezeAfterLock = rememberPreferenceState(HailData.AUTO_FREEZE_AFTER_LOCK, false)
        val shizuku by ShizukuConnection.state.collectAsState()
        SettingsSections { area ->
            if (area.shows(SettingsArea.SETUP)) {
                preference(key = "about_hail", title = { Text(stringResource(R.string.title_about)) },
                    icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                    onClick = { androidx.navigation.fragment.NavHostFragment.findNavController(this@SettingsFragment)
                        .navigate(R.id.nav_about) })
                listPreference(
                    key = HailData.WORKING_MODE,
                    defaultValue = HailData.MODE_DEFAULT,
                    onValueChange = ::onWorkingModeChange,
                    values = HailData.WORKING_MODE_VALUES,
                    valueToText = { it.toEntry(HailData.WORKING_MODE_VALUES, R.array.working_mode_entries) },
                    summary = { mode ->
                        val name = mode.toEntry(HailData.WORKING_MODE_VALUES, R.array.working_mode_entries)
                        val detail = when (mode.substringAfterLast('_')) {
                            HailData.DISABLE -> R.string.privacy_disable
                            HailData.HIDE -> R.string.privacy_hide
                            HailData.SUSPEND -> R.string.privacy_suspend
                            HailData.STOP -> R.string.privacy_stop
                            else -> null
                        }
                        if (detail == null) name else "$name\n${stringResource(detail)}"
                    },
                    titleId = R.string.working_mode,
                    icon = Icons.Outlined.Adb,
                    type = ListPreferenceType.ALERT_DIALOG
                )
                item(key = HailData.REBOOT_SAFE_FREEZING) {
                    val state = rememberPreferenceState(HailData.REBOOT_SAFE_FREEZING, false)
                    SwitchPreference(
                        value = state.value,
                        onValueChange = {
                            state.value = it
                            com.aistra.hail.app.AppManager.backendChanged()
                            app.setAutoFreezeService()
                        },
                        title = { Text(stringResource(R.string.reboot_safe_freezing)) },
                        summary = { Text(stringResource(R.string.reboot_safe_freezing_summary)) },
                        enabled = HTarget.Q,
                        icon = { Icon(Icons.Outlined.Restore, contentDescription = null) }
                    )
                }
                preference(key = "shizuku_connection", title = { Text(stringResource(R.string.shizuku_connection)) },
                    summary = { Text(stringResource(shizukuSummary(shizuku))) },
                    icon = { Icon(Icons.Outlined.Link, contentDescription = null) },
                    onClick = {
                        if (shizuku.status == ShizukuConnection.Status.PERMISSION_REQUIRED) {
                            requestShizukuAuthorization(null) {}
                        } else {
                            val intent = requireContext().packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                            if (intent != null) openExternal(intent)
                            else if (!shizuku.ready) HUI.showToast(R.string.shizuku_missing)
                        }
                    })
                switchPreference(
                    key = HailData.BIOMETRIC_LOGIN,
                    defaultValue = false,
                    onValueChange = { _, value ->
                        if (value && !com.aistra.hail.ui.DeviceUnlock.available(requireContext())) {
                            HUI.showToast(R.string.unlock_unavailable)
                            false
                        } else {
                            if (value) resetDynamicShortcuts()
                            true
                        }
                    },
                    titleId = R.string.action_biometric,
                    icon = Icons.Outlined.Fingerprint
                )
            }
            if (area.shows(SettingsArea.BACKUP)) {
                if (area == SettingsArea.ALL) horizontalDivider()
                preferenceCategory(key = "backup", title = { Text(stringResource(R.string.backup_title)) })
                preference(key = "backup_save", title = { Text(stringResource(R.string.backup_save)) },
                    summary = { Text(stringResource(R.string.backup_file_contents)) },
                    icon = { Icon(Icons.Outlined.Save, contentDescription = null) },
                    onClick = { saveBackup.launch("Hail-backup.json") })
                preference(key = "backup_restore", title = { Text(stringResource(R.string.backup_restore)) },
                    icon = { Icon(Icons.Outlined.Restore, contentDescription = null) },
                    onClick = { loadBackup.launch(arrayOf("application/json", "text/*", "application/octet-stream")) })
            }
            if (area.shows(SettingsArea.DIAGNOSTICS)) {
                if (area == SettingsArea.ALL) horizontalDivider()
                preferenceCategory(key = "debug", title = { Text(stringResource(R.string.debug_mode)) })
                item(key = DecisionLog.PREF) {
                    val recording = remember { mutableStateOf(DecisionLog.enabled) }
                    SwitchPreference(value = recording.value, onValueChange = {
                        DecisionLog.setEnabled(it)
                        recording.value = it
                    }, title = { Text(stringResource(R.string.debug_logging)) },
                        summary = { Text(stringResource(R.string.debug_logging_summary)) },
                        icon = { Icon(Icons.Outlined.BugReport, contentDescription = null) })
                }
                item(key = "diagnostic_detail") {
                    val detail = remember { mutableStateOf(DecisionLog.verbosity) }
                    ListPreference(value = detail.value, onValueChange = {
                        DecisionLog.setVerbosity(it)
                        detail.value = it
                    }, values = DecisionLog.Verbosity.entries,
                        title = { Text(stringResource(R.string.debug_verbosity)) },
                        summary = { Text(stringResource(R.string.debug_verbosity_help)) },
                        icon = { Icon(Icons.AutoMirrored.Outlined.ManageSearch, contentDescription = null) },
                        type = ListPreferenceType.ALERT_DIALOG,
                        valueToText = { AnnotatedString(getString(if (it == DecisionLog.Verbosity.SUMMARY)
                            R.string.debug_verbosity_summary else R.string.debug_verbosity_verbose)) })
                }
                preference(key = "erase_debug_log", title = { Text(stringResource(R.string.erase_debug_log)) },
                    icon = { Icon(Icons.Outlined.CleaningServices, contentDescription = null) },
                    onClick = {
                        PrivateDialogBuilder(requireContext()).setMessage(R.string.erase_debug_confirm)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.erase_debug_log) { _, _ ->
                                lifecycleScope.launch {
                                    runCatching { DecisionLog.clear() }
                                        .onSuccess { HUI.showToast(R.string.debug_log_cleared) }
                                        .onFailure { HUI.showToast(R.string.debug_clear_failed) }
                                }
                            }.show()
                    })
                if (com.aistra.hail.BuildConfig.APPLICATION_ID == "com.aistra.hail.debug" &&
                    com.aistra.hail.rog.RogDevice.isAsus) {
                    preference(key = "preview_live_power", title = { Text(stringResource(R.string.preview_live_power)) },
                        summary = { Text(stringResource(R.string.preview_live_summary)) },
                        icon = { Icon(Icons.Outlined.BugReport, contentDescription = null) },
                        onClick = {
                            val gate = (activity as? com.aistra.hail.ui.main.MainActivity)?.liveReading
                            if (gate != null) {
                                if (com.aistra.hail.utils.DiagnosticPrivacy.enabled(app)) {
                                    gate.revoke()
                                    HUI.showToast(R.string.preview_power_private)
                                } else {
                                    val active = gate.allowed(android.os.SystemClock.elapsedRealtime())
                                    PrivateDialogBuilder(requireContext()).setTitle(R.string.preview_live_power)
                                        .setMessage(if (active) R.string.preview_live_active else R.string.preview_live_notice)
                                        .setPositiveButton(if (active) R.string.preview_live_revoke else R.string.preview_live_allow) { _, _ ->
                                            if (active) gate.revoke() else gate.allow(android.os.SystemClock.elapsedRealtime())
                                            HUI.showToast(if (active) R.string.preview_live_off else R.string.preview_live_on)
                                        }.setNegativeButton(android.R.string.cancel, null).show()
                                }
                            }
                        })
                    preference(key = "preview_power_export", title = { Text(stringResource(R.string.preview_power_export)) },
                        summary = { Text(stringResource(R.string.preview_power_summary)) },
                        icon = { Icon(Icons.Outlined.SaveAlt, contentDescription = null) },
                        onClick = {
                            if (com.aistra.hail.utils.DiagnosticPrivacy.enabled(app)) {
                                HUI.showToast(R.string.preview_power_private)
                            } else {
                                val phases = arrayOf("Unavailable", "Before", "Offline", "After", "Final")
                                PrivateDialogBuilder(requireContext()).setTitle(R.string.preview_power_phase)
                                    .setItems(phases) { _, index ->
                                        savePreviewEvidence.launch("Hail-Preview-${phases[index]}.jsonl")
                                    }.setNegativeButton(android.R.string.cancel, null).show()
                            }
                        })
                }
                preference(key = "export_debug_log", title = { Text(stringResource(R.string.debug_export)) },
                    summary = { Text(stringResource(R.string.debug_file_contents)) },
                    icon = { Icon(Icons.Outlined.SaveAlt, contentDescription = null) },
                    onClick = { saveDebugLog.launch(DecisionLog.suggestedName()) })
            }
            if (area.shows(SettingsArea.DISPLAY)) {
                if (area == SettingsArea.ALL) horizontalDivider()
                preferenceCategory(key = "customize", title = { Text(text = stringResource(R.string.title_customize)) })
                preference(
                    key = HailData.APP_THEME,
                    title = { Text(stringResource(R.string.app_theme)) },
                    summary = { Text(stringResource(R.string.theme_dark_grey)) },
                    icon = { Icon(Icons.Outlined.DarkMode, contentDescription = null) }
                )
                listPreference(
                    key = HailData.ICON_PACK,
                    defaultValue = HailData.ACTION_NONE,
                    onValueChange = { _, _ ->
                        AppIconCache.clear()
                        true
                    },
                    values = mutableListOf(HailData.ACTION_NONE).apply {
                        addAll(Intent(Intent.ACTION_MAIN).addCategory("com.anddoes.launcher.THEME").let {
                            if (HTarget.T) app.packageManager.queryIntentActivities(
                                it, PackageManager.ResolveInfoFlags.of(0)
                            ) else app.packageManager.queryIntentActivities(it, 0)
                        }.map { it.activityInfo.packageName })
                    },
                    titleId = R.string.icon_pack,
                    icon = Icons.Outlined.Palette,
                    summary = { iconPackName(it) },
                    valueToText = ::iconPackName
                )
                switchPreference(
                    key = HailData.GRAYSCALE_ICON,
                    defaultValue = true,
                    titleId = R.string.grayscale_icon,
                    icon = Icons.Outlined.FilterBAndW
                )
                switchPreference(
                    key = HailData.COMPACT_ICON,
                    defaultValue = false,
                    titleId = R.string.compact_icon,
                    icon = Icons.Outlined.Apps
                )
                switchPreference(
                    key = HailData.SYNTHESIZE_ADAPTIVE_ICONS,
                    defaultValue = false,
                    titleId = R.string.synthesize_adaptive_icons,
                    icon = Icons.Outlined.Layers
                )
                sliderPreference(
                    key = HailData.HOME_FONT_SIZE,
                    defaultValue = 14f,
                    title = { Text(text = stringResource(R.string.home_font_size)) },
                    valueRange = 11f..16f,
                    valueSteps = 4,
                    icon = { Icon(imageVector = Icons.Outlined.TextFields, contentDescription = null) },
                    valueText = { Text(text = "%.0f".format(it)) },
                )
                switchPreference(
                    key = HailData.FUZZY_SEARCH,
                    defaultValue = false,
                    titleId = R.string.fuzzy_search,
                    icon = Icons.AutoMirrored.Outlined.ManageSearch
                )
                switchPreference(
                    key = HailData.NINE_KEY_SEARCH,
                    defaultValue = false,
                    titleId = R.string.nine_key,
                    icon = Icons.Outlined.Dialpad
                )
                listPreference(
                    key = HailData.TILE_ACTION,
                    defaultValue = HailData.tileAction,
                    values = HailData.TILE_ACTION_VALUES,
                    entriesId = R.array.tile_action_entries,
                    titleId = R.string.tile_action,
                    icon = Icons.Outlined.DashboardCustomize
                )
            }
            if (area.shows(SettingsArea.FREEZE)) {
                if (area == SettingsArea.ALL) horizontalDivider()
                preferenceCategory(key = "auto_freeze", title = { Text(text = stringResource(R.string.auto_freeze)) })
                switchPreference(
                    rememberState = { autoFreezeAfterLock },
                    onValueChange = { _, value ->
                        if (value && !HSystem.checkOpUsageStats(requireContext())) {
                            openExternal(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            false
                        } else {
                            app.setAutoFreezeService(value)
                            true
                        }
                    },
                    titleId = R.string.auto_freeze_after_lock,
                    icon = Icons.Outlined.ScreenLockPortrait
                )
                sliderPreference(
                    key = HailData.AUTO_FREEZE_DELAY,
                    defaultValue = 0f,
                    title = { Text(text = stringResource(R.string.auto_freeze_delay)) },
                    valueRange = 0f..30f,
                    valueSteps = 29,
                    enabled = { autoFreezeAfterLock.value },
                    icon = { Icon(imageVector = Icons.Outlined.LockClock, contentDescription = null) },
                    valueText = { Text(text = "%.0f".format(it)) },
                )
                switchPreference(
                    key = HailData.SKIP_WHILE_CHARGING,
                    defaultValue = false,
                    titleId = R.string.skip_while_charging,
                    icon = Icons.Outlined.BatteryChargingFull
                )
                preference(
                    key = "screen_off_foreground_protection",
                    title = { Text(stringResource(R.string.screen_off_foreground_protection)) },
                    summary = { Text(stringResource(if (usageAccessGranted.value)
                        R.string.screen_off_foreground_protection_ready else R.string.screen_off_foreground_protection_setup)) },
                    icon = { Icon(imageVector = Icons.Outlined.Android, contentDescription = null) },
                    onClick = {
                        openExternal(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                )
                switchPreference(
                    key = HailData.SKIP_FOREGROUND_APP,
                    defaultValue = false,
                    onValueChange = { _, value ->
                        if (value && !HSystem.checkOpUsageStats(requireContext())) {
                            openExternal(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            false
                        } else true
                    },
                    titleId = R.string.skip_foreground_manual,
                    icon = Icons.Outlined.Android
                )
                switchPreference(
                    key = HailData.SKIP_NOTIFYING_APP,
                    defaultValue = false,
                    onValueChange = { _, value ->
                        val isGranted = NotificationManagerCompat.getEnabledListenerPackages(requireContext())
                            .contains(requireContext().packageName)
                        if (value && !isGranted) {
                            app.setAutoFreezeServiceEnabled(true)
                            openExternal(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            false
                        } else true
                    },
                    titleId = R.string.skip_notifying_app,
                    icon = Icons.Outlined.NotificationsActive
                )
            }
            if (area.shows(SettingsArea.SHORTCUTS)) {
                if (area == SettingsArea.ALL) horizontalDivider()
                preferenceCategory(key = "shortcuts", title = { Text(text = stringResource(R.string.title_shortcuts)) })
                switchPreference(key = HailData.RECENT_SHORTCUTS, defaultValue = false,
                    titleId = R.string.recent_shortcuts, icon = Icons.Outlined.AppShortcut,
                    onValueChange = { _, enabled ->
                        if (!enabled) app.clearRecentShortcuts()
                        true
                    })
                preference(
                    key = "add_pin_shortcut",
                    title = { Text(text = stringResource(R.string.action_add_pin_shortcut)) },
                    icon = { Icon(imageVector = Icons.AutoMirrored.Outlined.Shortcut, contentDescription = null) },
                    onClick = ::addPinShortcut
                )
                preference(
                    key = "add_all_app_shortcuts",
                    title = { Text(stringResource(R.string.add_all_app_shortcuts)) },
                    summary = { Text(stringResource(R.string.add_all_app_shortcuts_summary)) },
                    icon = { Icon(Icons.Outlined.Apps, contentDescription = null) },
                    onClick = { ShortcutBatchActivity.launch(requireContext()) }
                )
                preference(
                    key = "shortcut_assistant",
                    title = { Text(stringResource(R.string.shortcut_assistant_settings_title)) },
                    summary = {
                        Text(stringResource(if (shortcutAssistantEnabled.value)
                            R.string.shortcut_assistant_settings_ready else R.string.shortcut_assistant_settings_setup))
                    },
                    icon = { Icon(Icons.Outlined.AccessibilityNew, contentDescription = null) },
                    onClick = { ShortcutPinAccessibilityService.openSettings(requireContext()) }
                )
                preference(
                    key = "refresh_home_surfaces",
                    title = { Text(stringResource(R.string.home_surfaces_repair)) },
                    summary = { Text(stringResource(repairMessage.value)) },
                    icon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                    onClick = {
                        if (homeSurfaceRepairJob?.isActive != true) {
                            homeSurfaceRepairJob = viewLifecycleOwner.lifecycleScope.launch {
                                repairMessage.value = R.string.home_surfaces_refreshing
                                val refreshed = try {
                                    withContext(Dispatchers.IO) {
                                        AllAppsWidget.refresh(app)
                                        HShortcuts.refreshPinnedAppShortcuts(regenerateIcons = true)
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    HLog.e(error)
                                    false
                                }
                                repairMessage.value = if (refreshed) R.string.home_surfaces_refreshed
                                    else R.string.home_surfaces_refresh_failed
                            }
                        }
                    }
                )
                preference(key = "launcher_backup_restore_help",
                    title = { Text(stringResource(R.string.launcher_backup_restore_title)) },
                    summary = { Text(stringResource(if (showLauncherRestoreHelp.value)
                        R.string.launcher_backup_restore_steps else R.string.launcher_backup_restore_summary)) },
                    icon = { Icon(Icons.Outlined.Restore, contentDescription = null) },
                    onClick = { showLauncherRestoreHelp.value = !showLauncherRestoreHelp.value })
                listPreference(
                    key = HailData.DYNAMIC_SHORTCUT_ACTION,
                    defaultValue = HailData.ACTION_NONE,
                    onValueChange = { _, action ->
                        HShortcuts.removeAllDynamicShortcuts()
                        HShortcuts.addDynamicShortcutAction(action)
                        true
                    },
                    values = HailData.DYNAMIC_SHORTCUT_ACTIONS,
                    entriesId = R.array.dynamic_shortcut_entries,
                    titleId = R.string.dynamic_shortcut_action,
                    icon = Icons.Outlined.AppShortcut
                )
                preference(
                    key = "clear_dynamic_shortcuts",
                    title = { Text(text = stringResource(R.string.action_clear_dynamic_shortcuts)) },
                    icon = { Icon(imageVector = Icons.Outlined.CleaningServices, contentDescription = null) },
                    onClick = ::resetDynamicShortcuts
                )
            }
        }
    }

    @Composable
    private fun BackupDialog() {
        val state by backups.state.collectAsState()
        val current = state
        if (current == BackupViewModel.State.Idle) return
        val dismiss = {
            backups.dismiss()
            if (current is BackupViewModel.State.Restored) activity.recreate()
        }
        AlertDialog(
            onDismissRequest = { if (current != BackupViewModel.State.Busy) dismiss() },
            title = { Text(stringResource(R.string.backup_title)) },
            text = {
                when (current) {
                    is BackupViewModel.State.Preview -> Column {
                        Text(stringResource(R.string.backup_preview, current.data.apps.size, current.data.tags.size))
                        if (current.data.frozenStates.isNotEmpty()) {
                            if (HailData.workingMode != HailData.MODE_DEFAULT) Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.toggleable(current.applyStates, role = Role.Checkbox,
                                    onValueChange = backups::toggleStates)
                            ) {
                                Checkbox(checked = current.applyStates, onCheckedChange = null)
                                Text(stringResource(R.string.backup_apply_states, current.data.frozenStates.size))
                            } else Text(stringResource(R.string.backup_states_need_mode))
                        }
                    }
                    BackupViewModel.State.Busy -> CircularProgressIndicator()
                    BackupViewModel.State.Saved -> Text(stringResource(R.string.backup_saved))
                    is BackupViewModel.State.Restored -> Column {
                        Text(stringResource(if (current.partial) R.string.backup_partial_restore else R.string.backup_restored))
                        current.changed?.let { changed ->
                            Text(stringResource(R.string.backup_state_results, changed, current.unchanged,
                                current.unavailable, current.notInstalled, current.failed))
                        }
                        if (current.shortcutsFailed) Text(stringResource(R.string.backup_shortcut_failure))
                    }
                    else -> Text(stringResource(R.string.backup_failed))
                }
            },
            confirmButton = {
                if (current is BackupViewModel.State.Preview) TextButton(onClick = backups::confirm) {
                    Text(stringResource(R.string.backup_replace))
                } else if (current != BackupViewModel.State.Busy) TextButton(onClick = dismiss) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = {
                if (current is BackupViewModel.State.Preview) TextButton(onClick = dismiss) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    private fun LazyListScope.horizontalDivider() = item { HorizontalDivider() }

    private fun LazyListScope.switchPreference(
        rememberState: @Composable () -> MutableState<Boolean>,
        onValueChange: (MutableState<Boolean>, Boolean) -> Boolean = { _, _ -> true },
        @StringRes titleId: Int,
        enabled: Boolean = true,
        icon: ImageVector,
    ) = item(key = titleId, contentType = "SwitchPreference") {
        val state = rememberState()
        SwitchPreference(
            value = state.value,
            onValueChange = { if (onValueChange(state, it)) state.value = it },
            title = { Text(text = stringResource(titleId)) },
            enabled = enabled,
            icon = { Icon(imageVector = icon, contentDescription = null) })
    }

    private fun LazyListScope.switchPreference(
        key: String,
        defaultValue: Boolean,
        onValueChange: (MutableState<Boolean>, Boolean) -> Boolean = { _, _ -> true },
        @StringRes titleId: Int,
        enabled: Boolean = true,
        icon: ImageVector,
    ) = switchPreference(
        rememberState = { rememberPreferenceState(key, defaultValue) },
        onValueChange = onValueChange,
        titleId = titleId,
        enabled = enabled,
        icon = icon
    )

    private fun LazyListScope.listPreference(
        key: String,
        defaultValue: String,
        onValueChange: (MutableState<String>, String) -> Boolean = { _, _ -> true },
        values: List<String>,
        @StringRes titleId: Int,
        icon: ImageVector,
        summary: @Composable (String) -> String,
        type: ListPreferenceType = ListPreferenceType.DROPDOWN_MENU,
        valueToText: (String) -> String
    ) = item(key = key, contentType = "ListPreference") {
        val state = rememberPreferenceState(key, defaultValue)
        ListPreference(
            value = state.value,
            onValueChange = { if (onValueChange(state, it)) state.value = it },
            values = values,
            title = { Text(text = stringResource(titleId)) },
            icon = { Icon(imageVector = icon, contentDescription = null) },
            summary = { Text(text = summary(state.value)) },
            type = type,
            valueToText = { AnnotatedString(valueToText(it)) })
    }

    private fun LazyListScope.listPreference(
        key: String,
        defaultValue: String,
        onValueChange: (MutableState<String>, String) -> Boolean = { _, _ -> true },
        values: List<String>,
        @ArrayRes entriesId: Int,
        @StringRes titleId: Int,
        icon: ImageVector,
        type: ListPreferenceType = ListPreferenceType.DROPDOWN_MENU
    ) = listPreference(
        key = key,
        defaultValue = defaultValue,
        onValueChange = onValueChange,
        values = values,
        titleId = titleId,
        icon = icon,
        summary = { it.toEntry(values, entriesId) },
        type = type,
        valueToText = { it.toEntry(values, entriesId) })

    private fun String.toEntry(values: List<String>, @ArrayRes entriesId: Int): String =
        resources.getStringArray(entriesId).getOrNull(values.indexOf(this)) ?: this

    private fun openExternal(intent: Intent) {
        try {
            startActivity(intent)
        } catch (error: android.content.ActivityNotFoundException) {
            HUI.showToast(R.string.activity_not_found)
        } catch (error: SecurityException) {
            HUI.showToast(R.string.activity_not_found)
        }
    }

    private fun resetDynamicShortcuts() {
        HShortcuts.removeAllDynamicShortcuts()
        HShortcuts.addDynamicShortcutAction(HailData.dynamicShortcutAction)
    }

    private fun iconPackName(pack: String): String = if (pack == HailData.ACTION_NONE) getString(R.string.action_none)
    else HPackages.getApplicationInfoOrNull(pack)?.loadLabel(app.packageManager)?.toString() ?: pack

    private fun addPinShortcut() {
        PrivateDialogBuilder(requireActivity()).setTitle(R.string.action_add_pin_shortcut)
            .setItems(R.array.pin_shortcut_entries) { _, which ->
                when (which) {
                    0 -> PrivateDialogBuilder(requireActivity()).setTitle(R.string.action_freeze_tag)
                        .setItems(HailData.tags.map { it.first }.toTypedArray()) { _, index ->
                            val tag = HailData.tags[index].first
                            HShortcuts.addPinShortcut(
                                AppCompatResources.getDrawable(
                                    requireContext(), R.drawable.ic_round_frozen_shortcut
                                )!!,
                                HailApi.ACTION_FREEZE_TAG + tag,
                                tag,
                                HailApi.getIntentForTag(HailApi.ACTION_FREEZE_TAG, tag)
                            )
                        }.setNegativeButton(android.R.string.cancel, null).show()

                    1 -> PrivateDialogBuilder(requireActivity()).setTitle(R.string.action_unfreeze_tag)
                        .setItems(HailData.tags.map { it.first }.toTypedArray()) { _, index ->
                            val tag = HailData.tags[index].first
                            HShortcuts.addPinShortcut(
                                AppCompatResources.getDrawable(
                                    requireContext(), R.drawable.ic_round_unfrozen_shortcut
                                )!!,
                                HailApi.ACTION_UNFREEZE_TAG + tag,
                                tag,
                                HailApi.getIntentForTag(HailApi.ACTION_UNFREEZE_TAG, tag)
                            )
                        }.setNegativeButton(android.R.string.cancel, null).show()

                    2 -> HShortcuts.addPinShortcut(
                        AppCompatResources.getDrawable(
                            requireContext(), R.drawable.ic_round_frozen_shortcut
                        )!!,
                        HailApi.ACTION_FREEZE_ALL,
                        getString(R.string.action_freeze_all),
                        Intent(HailApi.ACTION_FREEZE_ALL)
                    )

                    3 -> HShortcuts.addPinShortcut(
                        AppCompatResources.getDrawable(
                            requireContext(), R.drawable.ic_round_unfrozen_shortcut
                        )!!,
                        HailApi.ACTION_UNFREEZE_ALL,
                        getString(R.string.action_unfreeze_all),
                        Intent(HailApi.ACTION_UNFREEZE_ALL)
                    )

                    4 -> HShortcuts.addPinShortcut(
                        AppCompatResources.getDrawable(
                            requireContext(), R.drawable.ic_round_frozen_shortcut
                        )!!,
                        HailApi.ACTION_FREEZE_NON_WHITELISTED,
                        getString(R.string.action_freeze_non_whitelisted),
                        Intent(HailApi.ACTION_FREEZE_NON_WHITELISTED)
                    )

                    5 -> HShortcuts.addPinShortcut(
                        AppCompatResources.getDrawable(
                            requireContext(), R.drawable.ic_outline_lock_shortcut
                        )!!, HailApi.ACTION_LOCK, getString(R.string.action_lock), Intent(HailApi.ACTION_LOCK)
                    )

                    6 -> HShortcuts.addPinShortcut(
                        AppCompatResources.getDrawable(
                            requireContext(), R.drawable.ic_outline_lock_shortcut
                        )!!,
                        HailApi.ACTION_LOCK_FREEZE,
                        getString(R.string.action_lock_freeze),
                        Intent(HailApi.ACTION_LOCK_FREEZE)
                    )
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    fun onWorkingModeChange(rememberState: MutableState<String>, mode: String): Boolean {
        // A delayed grant must not overwrite a different mode selected while the dialog was open.
        val ticket = requests.next()
        modePermissionJob?.cancel()
        val trace = DecisionLog.begin("settings", "select_mode", mode)
        trace?.event("mode_requested", null, "previousMode" to HailData.workingMode)
        fun decision(accepted: Boolean, reason: String): Boolean {
            trace?.event("mode_decision", null, "accepted" to accepted, "reason" to reason)
            return accepted
        }
        // Show/hide terminal menu.
        activity.invalidateOptionsMenu()
        when {
            mode.startsWith(HailData.OWNER) -> if (!HPolicy.isDeviceOwnerActive) {
                PrivateDialogBuilder(requireActivity()).setTitle(R.string.title_set_owner)
                    .setMessage(getString(R.string.msg_set_owner, HPolicy.ADB_COMMAND))
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(android.R.string.copy) { _, _ -> HUI.copyText(HPolicy.ADB_COMMAND) }.show()
                    .findViewById<MaterialTextView>(android.R.id.message)?.setTextIsSelectable(true)
                return decision(false, "Device owner is inactive")
            }

            mode.startsWith(HailData.DHIZUKU) -> {
                if (!HTarget.O) {
                    HUI.showToast(R.string.dhizuku_android_requirement)
                    return decision(false, "Package delegation requires Android 8 or later")
                }
                modePermissionJob = viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val ready = withContext(Dispatchers.IO) { Dhizuku.init(app) }
                        if (!requests.current(ticket)) return@launch
                        val granted = ready && (Dhizuku.isPermissionGranted() || withTimeoutOrNull(60_000) {
                            callbackFlow {
                                Dhizuku.requestPermission(object : DhizukuRequestPermissionListener() {
                                    override fun onRequestPermission(grantResult: Int) {
                                        trySendBlocking(grantResult == PackageManager.PERMISSION_GRANTED)
                                    }
                                })
                                awaitClose()
                            }.first()
                        } == true)
                        if (!requests.current(ticket)) return@launch
                        val allowed = granted && Dhizuku.isPermissionGranted() && HDhizuku.setDelegatedScopes()
                        decision(allowed, "Dhizuku permission and package delegation response")
                        if (allowed) rememberState.value = mode else HUI.showToast(R.string.permission_denied)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        trace?.error("mode_check_failed", null, error)
                        HLog.e(error)
                        if (requests.current(ticket)) HUI.showToast(R.string.permission_denied)
                    }
                }
                return decision(false, "Checking Dhizuku permissions")
            }

            mode.startsWith(HailData.SU) -> if (!HShell.checkSU) {
                HUI.showToast(R.string.permission_denied)
                return decision(false, "Root shell unavailable")
            }

            mode == HailData.MODE_JAILBREAK_DISABLE -> if (
                ContextCompat.checkSelfPermission(
                    requireContext(),
                    CHANGE_COMPONENT_ENABLED_STATE
                ) == PackageManager.PERMISSION_DENIED
                && !HShell.grantSelfFreezePermission()
            ) {
                HUI.showToast(R.string.permission_denied)
                return decision(false, "CHANGE_COMPONENT_ENABLED_STATE unavailable")
            }

            mode.startsWith(HailData.SHIZUKU) -> {
                requestShizukuAuthorization(trace) {
                    rememberState.value = mode
                    activity.invalidateOptionsMenu()
                }
                return decision(false, "Checking Shizuku connection and permission")
            }

            mode.startsWith(HailData.ISLAND) -> {
                val hide = mode == HailData.MODE_ISLAND_HIDE
                fun granted() = if (hide) HIsland.freezePermissionGranted() else HIsland.suspendPermissionGranted()
                if (!HTarget.N || !HIsland.checkOwnerApp()) {
                    HUI.showToast(R.string.island_owner_required)
                    return decision(false, "Island profile owner unavailable")
                }
                if (granted()) return decision(true, "Island permission already granted")
                if (!requests.beginIsland(ticket) { accepted ->
                        val authorized = accepted && granted() && HIsland.checkOwnerApp()
                        decision(authorized, "Island permission and profile owner response")
                        if (authorized) rememberState.value = mode else HUI.showToast(R.string.permission_denied)
                    }) return decision(false, "Another Island request is pending")
                try {
                    requestPermissionLauncher.launch(if (hide) HIsland.PERMISSION_FREEZE_PACKAGE
                        else HIsland.PERMISSION_SUSPEND_PACKAGE)
                } catch (error: RuntimeException) {
                    trace?.error("mode_check_failed", null, error)
                    HLog.e(error)
                    requests.finishIsland(false)
                    return false
                }
                return decision(false, "Waiting for Island permission")
            }

            mode.startsWith(HailData.PRIVAPP) -> {
                val permission = if (mode == HailData.MODE_PRIVAPP_DISABLE) CHANGE_COMPONENT_ENABLED_STATE else "android.permission.FORCE_STOP_PACKAGES"
                if (ContextCompat.checkSelfPermission(requireContext(), permission) != PackageManager.PERMISSION_GRANTED) {
                    PrivateDialogBuilder(requireContext()).setMessage(R.string.privileged_mode_permission)
                        .setPositiveButton(android.R.string.ok, null).show()
                    return decision(false, "Required Android permission denied")
                }
            }
        }

        return decision(true, "Selected mode is available")
    }

    @StringRes
    private fun shizukuSummary(state: ShizukuConnection.State): Int = when (state.status) {
        ShizukuConnection.Status.STOPPED -> R.string.shizuku_connection_stopped
        ShizukuConnection.Status.UNSUPPORTED -> R.string.shizuku_connection_unsupported
        ShizukuConnection.Status.PERMISSION_REQUIRED -> R.string.shizuku_connection_permission
        ShizukuConnection.Status.DENIED -> R.string.shizuku_connection_denied
        ShizukuConnection.Status.READY -> when (state.uid) {
            0 -> R.string.shizuku_connection_root
            2000 -> R.string.shizuku_connection_shell
            else -> R.string.shizuku_connection_other
        }
    }

    private fun requestShizukuAuthorization(trace: DecisionTrace?, onAuthorized: () -> Unit) {
        modePermissionJob?.cancel()
        val request = requests.next()
        modePermissionJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val allowed = ShizukuConnection.requestPermission()
                if (!requests.current(request)) return@launch
                trace?.event("mode_decision", null, "accepted" to allowed,
                    "reason" to "Shizuku connection and permission response")
                if (allowed) onAuthorized() else {
                    val state = ShizukuConnection.state.value
                    HUI.showToast(if (state.status == ShizukuConnection.Status.PERMISSION_REQUIRED)
                        R.string.shizuku_permission_incomplete else shizukuSummary(state))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                trace?.error("mode_check_failed", null, error)
                HLog.e(error)
                ShizukuConnection.refreshAsync()
                HUI.showToast(R.string.shizuku_permission_incomplete)
            }
        }
    }

    override fun onDestroyView() {
        requests.stop()
        modePermissionJob?.cancel()
        modePermissionJob = null
        homeSurfaceRepairJob?.cancel()
        homeSurfaceRepairJob = null
        super.onDestroyView()
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_remove_owner -> (requireActivity() as MainActivity).ownerRemoveDialog()
            R.id.action_help -> if (!HUI.openLink(HailData.URL_README)) HUI.showToast(R.string.activity_not_found)
            else -> return false
        }
        return true
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_settings, menu)
    }

    override fun onPrepareMenu(menu: Menu) {
        super.onPrepareMenu(menu)
        menu.findItem(R.id.action_remove_owner).isVisible = HPolicy.isDeviceOwnerActive
    }
}
