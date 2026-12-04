package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.widget.Toast
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.firewall.FirewallCommands
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.profiles.ProfileTileSlots
import com.aistra.hail.firewall.receivers.FirewallControlReceiver
import com.aistra.hail.firewall.receivers.ScreenLockModeReceiver
import com.aistra.hail.firewall.services.FloatingButtonService
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.services.ScreenLockMonitorService
import com.aistra.hail.firewall.shell.RootShellExecutor
import com.aistra.hail.firewall.shell.ShellExecutorProvider
import com.aistra.hail.firewall.shell.ShellResult
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.vpn.FirewallVpnService
import com.aistra.hail.firewall.widgets.FirewallWidgetProvider
import com.aistra.hail.firewall.widgets.ProfileWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import java.util.concurrent.CancellationException
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher

object FirewallUtils {

    data class EnableTargets(val block: List<String>, val allow: List<String>)

    val stateLock = Mutex()
    @Volatile private var lastOperationErrors: Map<String, String> = emptyMap()

    /** Compatibility snapshot only; the UI receives its own receipt. */
    fun operationErrors(): Map<String, String> = lastOperationErrors

    private suspend fun performOperation(
        context: Context, prefs: SharedPreferences, kind: FirewallOperationKind,
        action: suspend (MutableMap<String, String>) -> Boolean
    ): FirewallOperationReceipt = withContext(Dispatchers.IO) {
        stateLock.withLock {
            val errors = linkedMapOf<String, String>()
            val backend = WorkingMode.of(context).name
            val success = try {
                action(errors)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                errors["_firewall"] = "Operation failed [OPERATION_EXCEPTION]: ${failure.javaClass.simpleName}: ${failure.message.orEmpty()}"
                false
            }
            if (!success && errors.isEmpty()) errors["_firewall"] = "Firewall operation could not be verified"
            val snapshot = errors.toMap()
            lastOperationErrors = snapshot
            FirewallOperationReceipt(kind, backend, success, snapshot,
                runCatching { loadFirewallEnabled(prefs) }.getOrDefault(true),
                runCatching { prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false) }.getOrDefault(true),
                PerUidFirewall.hasRecoveryState(context),
                runCatching { FreezeFirewall.tracked(context).isNotEmpty() }.getOrDefault(true),
                ForegroundTaskWatcher.isActive)
        }
    }

    private fun requireReady(context: Context, errors: MutableMap<String, String>): Boolean {
        val error = backendReadyError(context)
        if (error == 0) return true
        errors["_backend"] = "[BACKEND_NOT_READY] " + context.getString(error)
        return false
    }

    fun firewallMode(prefs: SharedPreferences): FirewallMode =
        FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))

    fun loadFirewallEnabled(prefs: SharedPreferences): Boolean {
        val enabled = prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
        if (!enabled) return false
        val savedElapsed = prefs.getLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, -1L)
        if (savedElapsed == -1L) return false
        return SystemClock.elapsedRealtime() >= savedElapsed
    }

    fun loadSelectedApps(context: Context, prefs: SharedPreferences): List<String> {
        val selfPkg = context.packageName
        return prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet())
            ?.filterNot { ShizukuPackageResolver.isShizukuPackage(context, it) || it == selfPkg }
            ?.toList() ?: emptyList()
    }

    fun applyNewAppPolicy(context: Context, key: String): Boolean {
        val packageName = AppKey.normalize(key)
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
        val mode = firewallMode(prefs)
        // New-app automation is not explicit consent to target a shared system UID.
        val implicitEligible = PerUidFirewall.resolveUid(context, packageName)
            ?.let { AppIds.isImplicitlyBlockable(it) } == true
        val autoFirewalled = enabled && implicitEligible &&
            prefs.getBoolean(MainActivity.KEY_AUTO_FIREWALL_NEW_APPS, false) &&
            mode != FirewallMode.WHITELIST
        if (autoFirewalled) {
            val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (selected.add(packageName)) {
                prefs.edit()
                    .putStringSet(MainActivity.KEY_SELECTED_APPS, selected)
                    .putInt(MainActivity.KEY_SELECTED_COUNT, selected.size)
                    .apply()
            }
        }
        if (autoFirewalled || (enabled && implicitEligible && mode == FirewallMode.WHITELIST)) {
            context.sendBroadcast(Intent(context, FirewallControlReceiver::class.java).apply {
                action = MainActivity.ACTION_FIREWALL_CONTROL
                putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, true)
                putExtra(MainActivity.EXTRA_PACKAGES_CSV, packageName)
                putExtra(FirewallControlReceiver.EXTRA_AUTOMATION_EVENT, true)
            })
        }
        return autoFirewalled
    }

    fun reapply(context: Context, prefs: SharedPreferences, key: String? = null) {
        val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()
        if (!loadFirewallEnabled(prefs) || (firewallMode(prefs) != FirewallMode.WHITELIST && key !in selected)) return
        context.sendBroadcast(Intent(context, FirewallControlReceiver::class.java).apply {
            action = MainActivity.ACTION_FIREWALL_CONTROL
            putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, true)
            putExtra(FirewallControlReceiver.EXTRA_REAPPLY_PACKAGE, key.orEmpty())
        })
    }

    /** A delayed package event must not turn the manual firewall back on after an explicit stop. */
    suspend fun refreshEnabled(context: Context, prefs: SharedPreferences, key: String): Boolean {
        return performOperation(context, prefs, FirewallOperationKind.REAPPLY) { errors ->
            requireReady(context, errors) && enableLocked(context, prefs, errors, reapplyKey = key)
        }.success
    }

    fun loadActivePackages(prefs: SharedPreferences): Set<String> {
        return prefs.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet()) ?: emptySet()
    }

    fun saveFirewallEnabled(context: Context, prefs: SharedPreferences, enabled: Boolean) {
        val elapsed = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val write: SharedPreferences.Editor.() -> Unit = {
            putBoolean(MainActivity.KEY_FIREWALL_ENABLED, enabled)
            if (enabled) putLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, elapsed) else remove(MainActivity.KEY_FIREWALL_SAVED_ELAPSED)
            putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, now)
            apply()
        }
        prefs.edit().write()
        try {
            context.createDeviceProtectedStorageContext()
                .getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                .edit().write()
        } catch (_: Exception) {
        }

        val intent = Intent(context, FirewallWidgetProvider::class.java)
        intent.action = MainActivity.ACTION_FIREWALL_STATE_CHANGED
        context.sendBroadcast(intent)

        notifyProfileSurfaces(context)

        ScreenLockMonitorService.sync(context)
        ForegroundDetectionService.sync(context)
    }

    fun notifyProfileSurfaces(context: Context) {
        ProfileTileSlots.refreshTiles(context)
        ProfileWidgetProvider.refreshAll(context)
    }

    fun saveActivePackages(prefs: SharedPreferences, packages: Set<String>) {
        prefs.edit()
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, packages)
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
            .apply()
    }

    private fun enableTargets(context: Context, prefs: SharedPreferences): EnableTargets? {
        val selected = loadSelectedApps(context, prefs)
        val mode = firewallMode(prefs)
        val targets = if (mode == FirewallMode.WHITELIST) {
            val result = WhitelistFilter.compute(context, selected, prefs.getBoolean(MainActivity.KEY_SHOW_SYSTEM_APPS, false))
            EnableTargets(result.toBlock, result.toAllow)
        } else {
            EnableTargets(selected, emptyList())
        }
        if (targets.block.isEmpty() && !mode.allowsDynamicSelection()) {
            return null
        }
        return targets
    }

    suspend fun toggleResult(context: Context, prefs: SharedPreferences, enable: Boolean): FirewallOperationReceipt =
        performOperation(context, prefs, if (enable) FirewallOperationKind.ENABLE else FirewallOperationKind.DISABLE) { errors ->
            if (!requireReady(context, errors)) false
            else if (enable) enableLocked(context, prefs, errors)
            else disableLocked(context, prefs, errors)
        }

    suspend fun toggle(context: Context, prefs: SharedPreferences, enable: Boolean): Boolean {
        val receipt = toggleResult(context, prefs, enable)
        if (!receipt.success) withContext(Dispatchers.Main) {
            Toast.makeText(context, context.getString(if (enable) R.string.hail_fw_failed_to_enable_firewall
                else R.string.hail_fw_failed_to_disable_firewall), Toast.LENGTH_SHORT).show()
        }
        return receipt.success
    }

    /** Explicit recovery after failed activation; recheck all safety conditions under stateLock. */
    suspend fun recoverResult(context: Context, prefs: SharedPreferences, expectedBackend: String): FirewallOperationReceipt =
        performOperation(context, prefs, FirewallOperationKind.RECOVER) { errors ->
            val backend = WorkingMode.of(context).name
            val eligible = backend == expectedBackend && RecoveryEligibility.canRestore(backend,
                loadFirewallEnabled(prefs) || prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false),
                PerUidFirewall.hasRecoveryState(context), FreezeFirewall.tracked(context).isNotEmpty(),
                ForegroundTaskWatcher.isActive)
            if (!eligible) {
                errors["_recovery"] = "[RECOVERY_REFUSED] Protection or recovery state changed; no rules were changed"
                false
            } else if (!requireReady(context, errors)) false
            else disableLocked(context, prefs, errors)
        }

    suspend fun applyDelta(
        context: Context, prefs: SharedPreferences, keys: List<String>, block: Boolean,
        syncSelection: Boolean = false
    ): Boolean = deltaResult(context, prefs, keys, block, syncSelection).success

    suspend fun deltaResult(
        context: Context, prefs: SharedPreferences, keys: List<String>, block: Boolean,
        syncSelection: Boolean = false
    ): FirewallOperationReceipt = performOperation(context, prefs, FirewallOperationKind.DELTA) { errors ->
        if (!requireReady(context, errors)) return@performOperation false
        val vpn = WorkingMode.of(context) == WorkingMode.VPN
        val candidates = keys.map { AppKey.normalize(it) }.flatMap { sharedUidKeys(context, it) }.distinct()
            .filterNot { isSelfOrBackend(context, it) || (vpn && AppKey.isSecondary(it)) }
        val whitelist = firewallMode(prefs) == FirewallMode.WHITELIST
        val targets = if (block) candidates.filter { key ->
            if (!PerUidFirewall.isBlockableKey(context, key)) false
            else if (whitelist) PerUidFirewall.resolveUidChecked(context, key)
                ?.let { AppIds.isImplicitlyBlockable(it) } == true
            else true
        } else candidates
        if (targets.isEmpty()) {
            errors["_firewall"] = "[NO_TARGETS] No eligible apps"
            return@performOperation false
        }
        val protected = if (block) emptySet() else FreezeFirewall.protectedKeys(context, prefs)
        val requested = if (block && syncSelection) modeAdapted(context, prefs, targets) else targets
        val toApply = requested.filterNot { it in protected }
        val executor = ShellExecutorProvider.forContext(context)
        if (block) {
            val chain = executor.exec(FirewallCommands.CHAIN3_ENABLE)
            if (!chain.success) {
                errors["_chain3"] = detail(chain)
                return@performOperation false
            }
        }
        val results = executor.execBatch(FirewallCommands.networkingAll(toApply, !block))
        logFailures(errors, toApply, results)
        val applied = toApply.filterIndexed { index, _ -> results.getOrNull(index)?.isEffectivelySuccess == true }
        writeSets(prefs, applied, targets - (toApply - applied.toSet()).toSet(), block, syncSelection)
        if (block && syncSelection) applyFailureSelectionPolicy(prefs, toApply - applied.toSet())
        if (block && syncSelection && !loadFirewallEnabled(prefs) &&
            (applied.isNotEmpty() || (toApply.isEmpty() && firewallMode(prefs).allowsDynamicSelection()))) {
            saveFirewallEnabled(context, prefs, true)
        }
        if (!block && !loadFirewallEnabled(prefs) && FreezeFirewall.tracked(context).isEmpty()) {
            val cleanup = executor.exec(FirewallCommands.CHAIN3_DISABLE)
            if (!cleanup.success) {
                errors["_chain3"] = detail(cleanup)
                return@performOperation false
            }
        }
        applied.size == toApply.size
    }

    suspend fun setBlockScope(context: Context, prefs: SharedPreferences, key: String, scope: String?): Boolean =
        scopeResult(context, prefs, key, scope).success

    suspend fun scopeResult(context: Context, prefs: SharedPreferences, key: String, scope: String?): FirewallOperationReceipt =
        performOperation(context, prefs, FirewallOperationKind.SCOPE) { errors ->
            if (key in FreezeFirewall.protectedKeys(context, prefs)) {
                errors[key] = "Automatic freeze protection owns this rule"
                return@performOperation false
            }
            val affected = loadActivePackages(prefs).filter { AppKey.packageOf(it) == AppKey.packageOf(key) }
            if (affected.isNotEmpty() && !requireReady(context, errors)) return@performOperation false
            val edit = prefs.edit()
            listOf(MainActivity.KEY_MOBILE_ONLY_APPS, MainActivity.KEY_WIFI_ONLY_APPS).forEach {
                val keys = prefs.getStringSet(it, emptySet()).orEmpty()
                edit.putStringSet(it, if (it == scope) keys + key else keys - key)
            }
            edit.apply()
            if (affected.isEmpty()) return@performOperation true
            if (WorkingMode.of(context) == WorkingMode.VPN) {
                val ok = FirewallVpnService.apply(context) {}
                if (!ok) errors["_backend"] = "VPN firewall update could not be verified"
                return@performOperation ok
            }
            val executor = ShellExecutorProvider.forContext(context)
            val cleared = executor.execBatch(FirewallCommands.unblockAll(affected))
            logFailures(errors, affected, cleared)
            val unblocked = affected.filterIndexed { index, _ -> cleared.getOrNull(index)?.isEffectivelySuccess == true }
            val blocked = executor.execBatch(FirewallCommands.blockAll(unblocked))
            logFailures(errors, unblocked, blocked)
            val lost = unblocked.filterIndexed { index, _ -> blocked.getOrNull(index)?.isEffectivelySuccess != true }
            if (lost.isNotEmpty()) saveActivePackages(prefs, loadActivePackages(prefs) - lost.toSet())
            lost.isEmpty() && unblocked.size == affected.size
        }

    private fun modeAdapted(context: Context, prefs: SharedPreferences, keys: List<String>): List<String> =
        FirewallTargets.effectiveBlockList(
            firewallMode(prefs),
            keys,
            ScreenLockModeReceiver.isDeviceLocked(context),
            FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        )

    private fun writeSets(prefs: SharedPreferences, applied: List<String>, selection: List<String>, block: Boolean, syncSelection: Boolean) {
        val active = loadActivePackages(prefs).toMutableSet()
        if (block) active.addAll(applied) else active.removeAll(applied.toSet())
        val edit = prefs.edit()
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, active)
            .putLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, SystemClock.elapsedRealtime())
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
        if (syncSelection) {
            val selected = (prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()) ?: emptySet()).toMutableSet()
            if (block != (firewallMode(prefs) == FirewallMode.WHITELIST)) {
                selected.addAll(selection)
            } else {
                selected.removeAll(selection.toSet())
            }
            edit.putStringSet(MainActivity.KEY_SELECTED_APPS, selected)
                .putInt(MainActivity.KEY_SELECTED_COUNT, selected.size)
        }
        edit.apply()
    }

    // stateLock is held by performOperation.
    private suspend fun enableLocked(context: Context, prefs: SharedPreferences,
        errors: MutableMap<String, String>, reapplyKey: String? = null): Boolean {
        val mode = firewallMode(prefs)
        if (reapplyKey != null && (!loadFirewallEnabled(prefs) ||
                (mode != FirewallMode.WHITELIST && reapplyKey !in loadSelectedApps(context, prefs)))) return true
        val targets = withContext(Dispatchers.Main) { enableTargets(context, prefs) }
        if (targets == null) {
            errors["_firewall"] = "[NO_TARGETS] " + context.getString(R.string.hail_fw_no_apps_selected)
            return false
        }
        val executor = ShellExecutorProvider.forContext(context)
        val successful = mutableListOf<String>()
        val stuck = mutableListOf<String>()
        val protected = FreezeFirewall.protectedKeys(context, prefs)
        val protectedActive = FreezeFirewall.verifiedKeys(context, prefs).intersect(protected)
        val chainResult = executor.exec(FirewallCommands.CHAIN3_ENABLE)
        val chainOk = chainResult.isEffectivelySuccess
        if (!chainOk) errors["_chain3"] = detail(chainResult)
        if (chainOk) {
            val toBlock = modeAdapted(context, prefs, targets.block).distinct().filterNot {
                isSelfOrBackend(context, it) || it in protectedActive
            }
            val toAllow = targets.allow.filterNot { isSelfOrBackend(context, it) || it in protected }
            val stale = (loadActivePackages(prefs) - toBlock.toSet() - protected).toList()
            val cleared = executor.execBatch(FirewallCommands.unblockAll(stale + toAllow))
            logFailures(errors, stale + toAllow, cleared)
            stale.forEachIndexed { index, pkg -> if (cleared.getOrNull(index)?.isEffectivelySuccess != true) stuck.add(pkg) }
            val results = executor.execBatch(FirewallCommands.blockAll(toBlock))
            logFailures(errors, toBlock, results)
            toBlock.forEachIndexed { index, pkg -> if (results.getOrNull(index)?.isEffectivelySuccess == true) successful.add(pkg) }
            applyFailureSelectionPolicy(prefs, toBlock - successful.toSet())
        }
        if (chainOk && (successful.isNotEmpty() || protectedActive.any { it in targets.block } || mode.allowsDynamicSelection())) {
            saveFirewallEnabled(context, prefs, true)
            saveActivePackages(prefs, (successful + stuck).toSet() + protectedActive)
            if (prefs.getBoolean(FloatingButtonService.KEY_FLOATING_BUTTON_ENABLED, false)) {
                withContext(Dispatchers.Main) { FloatingButtonService.start(context) }
            }
            return true
        }
        return false
    }

    private suspend fun disableLocked(context: Context, prefs: SharedPreferences,
        errors: MutableMap<String, String>): Boolean {
        val mode = firewallMode(prefs)
        val toUnblock = loadActivePackages(prefs).toMutableList()
        if (mode.requiresForegroundDetection()) {
            val currentFgApp = prefs.getString(MainActivity.KEY_SMART_FOREGROUND_APP, null)
            if (!currentFgApp.isNullOrEmpty() && !toUnblock.contains(currentFgApp)) toUnblock.add(currentFgApp)
        }
        val executor = ShellExecutorProvider.forContext(context)
        toUnblock.addAll(prefs.getStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty())
        val tracked = FreezeFirewall.tracked(context)
        val protected = FreezeFirewall.protectedKeys(context, prefs).toMutableSet()
        // Pending automatic ownership must also prevent global chain cleanup.
        tracked.forEach { protected.addAll(sharedUidKeys(context, it)); protected.add(it) }
        val keepAutomatic = tracked.isNotEmpty()
        val targets = if (keepAutomatic || WorkingMode.of(context) == WorkingMode.VPN)
            toUnblock.distinct().filterNot { isSelfOrBackend(context, it) || it in protected } else emptyList()
        val results = executor.execBatch(FirewallCommands.unblockAll(targets))
        logFailures(errors, targets, results)
        val chainResult = if (keepAutomatic) ShellResult(0, "", "") else executor.exec(FirewallCommands.CHAIN3_DISABLE)
        val chainOk = chainResult.success
        if (!chainOk) errors["_chain3"] = detail(chainResult)
        val ok = chainOk && targets.indices.all { results.getOrNull(it)?.isEffectivelySuccess == true }
        if (ok) {
            prefs.edit().putString(MainActivity.KEY_SMART_FOREGROUND_APP, "")
                .putString(ForegroundDetectionService.KEY_PROTECTION_ERROR, "")
                .putStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES, emptySet()).apply()
            saveFirewallEnabled(context, prefs, false)
            saveActivePackages(prefs, FreezeFirewall.verifiedKeys(context, prefs).intersect(protected))
        }
        return ok
    }

    private suspend fun sharedUidKeys(context: Context, key: String): List<String> =
        PerUidFirewall.foregroundGroup(context, key).ifEmpty { listOf(key) }

    private fun isSelfOrBackend(context: Context, key: String): Boolean =
        AppKey.packageOf(key) == context.packageName || ShizukuPackageResolver.isShizukuPackage(context, AppKey.packageOf(key))

    private fun detail(result: ShellResult): String =
        result.stderr.ifBlank { result.stdout }.trim().ifEmpty { "Backend failure (exit=${result.exitCode})" }

    private fun logFailures(errors: MutableMap<String, String>, keys: List<String>, results: List<ShellResult>) {
        keys.forEachIndexed { index, key ->
            val result = results.getOrElse(index) { ShellResult(1, "", "Backend returned no result") }
            if (!result.isEffectivelySuccess) errors[key] = detail(result)
        }
    }

    private fun applyFailureSelectionPolicy(prefs: SharedPreferences, failed: List<String>) {
        if (failed.isEmpty() || (prefs.getBoolean(MainActivity.KEY_SKIP_ERROR_DIALOG, false) &&
                prefs.getBoolean(MainActivity.KEY_KEEP_ERROR_APPS_SELECTED, false))) return
        val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()
        val next = if (firewallMode(prefs) == FirewallMode.WHITELIST) selected + failed else selected - failed.toSet()
        prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, next).putInt(MainActivity.KEY_SELECTED_COUNT, next.size).apply()
    }

    /** Changing an active backend is not a reconnect. Keep its ownership intact. */
    fun backendChangeLocked(context: Context, prefs: SharedPreferences): Boolean = runCatching {
        prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false) ||
            loadFirewallEnabled(prefs) || FreezeFirewall.owners(prefs).isNotEmpty() ||
            PerUidFirewall.hasRecoveryState(context) || ForegroundTaskWatcher.isActive
    }.getOrDefault(true)

    suspend fun changeWorkingMode(context: Context, mode: WorkingMode): Boolean = withContext(Dispatchers.IO) {
        stateLock.withLock {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            if (WorkingMode.of(context) == mode) return@withLock true
            if (backendChangeLocked(context, prefs)) return@withLock false
            setWorkingMode(prefs, mode)
        }
    }

    fun setWorkingMode(prefs: SharedPreferences, mode: WorkingMode): Boolean {
        val vpn = mode == WorkingMode.VPN
        val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()
        val parked = prefs.getStringSet(MainActivity.KEY_VPN_PARKED_APPS, emptySet()).orEmpty()
        val secondary = selected.filterTo(mutableSetOf()) { AppKey.isSecondary(it) }
        val next = if (vpn) selected - secondary else selected + parked
        val edit = prefs.edit()
            .putString(MainActivity.KEY_WORKING_MODE, mode.name)
            .putStringSet(MainActivity.KEY_SELECTED_APPS, next)
            .putInt(MainActivity.KEY_SELECTED_COUNT, next.size)
            .putStringSet(MainActivity.KEY_VPN_PARKED_APPS, if (vpn) parked + secondary else emptySet())
        if (vpn && firewallMode(prefs).unavailableInVpn()) {
            edit.putString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.ADAPTIVE.name)
                .putBoolean(MainActivity.KEY_SKIP_ENABLE_CONFIRM, true)
        }
        return edit.commit()
    }

    private fun backendReadyError(context: Context): Int {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val mode = prefs.getString(MainActivity.KEY_WORKING_MODE, "SHIZUKU") ?: "SHIZUKU"
        return when (mode) {
            "ROOT" -> if (RootShellExecutor.hasRootAccess()) 0 else R.string.hail_fw_root_not_found_message
            "LADB" -> if (PersistentDaemonManager(context).isDaemonRunning()) 0 else R.string.hail_fw_daemon_not_running
            "VPN" -> 0
            else -> when (FirewallShizukuConnection.refresh().status) {
                FirewallShizukuConnection.Status.READY -> 0
                FirewallShizukuConnection.Status.STOPPED -> R.string.hail_fw_shizuku_not_running
                FirewallShizukuConnection.Status.UNSUPPORTED -> R.string.hail_fw_shizuku_version_too_old
                else -> R.string.hail_fw_shizuku_permission_required
            }
        }
    }

    fun checkBackendReady(context: Context, showToast: Boolean = true): Boolean {
        val error = backendReadyError(context)
        if (error != 0 && showToast) Toast.makeText(context, context.getString(error), Toast.LENGTH_SHORT).show()
        return error == 0
    }
}
