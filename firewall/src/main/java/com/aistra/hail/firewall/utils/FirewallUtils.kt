package com.aistra.hail.firewall.utils

import android.content.Context
import android.os.Build
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.firewall.FirewallCommands
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.model.Profile
import com.aistra.hail.firewall.profiles.ProfileTileSlots
import com.aistra.hail.firewall.profiles.ProfilesStore
import com.aistra.hail.firewall.receivers.FirewallControlReceiver
import com.aistra.hail.firewall.receivers.ScreenLockModeReceiver
import com.aistra.hail.firewall.services.FloatingButtonService
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.services.ScreenLockMonitorService
import com.aistra.hail.firewall.shell.RootShellExecutor
import com.aistra.hail.firewall.shell.ShellExecutorProvider
import com.aistra.hail.firewall.shell.ShellResult
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.widgets.FirewallWidgetProvider
import com.aistra.hail.firewall.widgets.ProfileWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import java.util.concurrent.CancellationException
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.shell.ShellExecutor

object FirewallUtils {

    data class EnableTargets(val block: List<String>, val allow: List<String>)

    val stateLock = Mutex()
    @Volatile private var lastOperationErrors: Map<String, String> = emptyMap()

    /** Compatibility snapshot only; the UI receives its own receipt. */
    fun operationErrors(): Map<String, String> = lastOperationErrors

    private suspend fun performOperation(
        context: Context, prefs: SharedPreferences, kind: FirewallOperationKind,
        prepare: (() -> FirewallOperationKind?)? = null,
        action: suspend (MutableMap<String, String>) -> Boolean
    ): FirewallOperationReceipt = withContext(Dispatchers.IO) {
        stateLock.withLock {
            PrivacyEnforcementCoordinator.invalidateEvidence()
            val errors = linkedMapOf<String, String>()
            val backend = WorkingMode.of(context).name
            val started = SystemClock.elapsedRealtime()
            var operation = kind
            var performed = true
            var before = "UNKNOWN operation not started" to "UNKNOWN operation not started"
            var success = try {
                ManualFirewallState.initialize(context, prefs)
                if (prepare != null) {
                    val prepared = prepare()
                    performed = prepared != null
                    if (prepared != null) operation = prepared
                }
                // Explicit toggle intent is already durable before optional IPC can suspend.
                before = PerUidFirewall.helperDiagnostics(context)
                action(errors)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                errors["_firewall"] = "Operation failed [OPERATION_EXCEPTION]: ${failure.javaClass.simpleName}: ${failure.message.orEmpty()}"
                false
            }
            val absentCandidates = errors.filterValues { "PACKAGE_NOT_INSTALLED" in FirewallFailureCategories.of(listOf(it)) }.keys
            val absent = PerUidFirewall.absentUnownedRequestKeys(context, absentCandidates)
            if (absent.isNotEmpty()) {
                val exhaustedRequest = ManualFirewallActivationPolicy.allRequestedTargetsAbsent(
                    ManualFirewallState.intent(prefs), ManualFirewallState.requestedKeys(prefs), absent)
                ManualFirewallState.retireAbsentRequests(prefs, absent)
                absent.forEach(errors::remove)
                // Completing an absent request establishes no block and never adds
                // it to verifiedKeys. Live or uncertain identities remain pending.
                if (exhaustedRequest) {
                    errors["_firewall"] = listOfNotNull(errors["_firewall"],
                        "No installed eligible app targets remain [NO_TARGETS]").joinToString("; ")
                    success = false
                    // Keep selection, intent and owned-chain recovery. This changes
                    // only the manual enabled presentation, never another owner's rule.
                    saveFirewallEnabled(context, prefs, false)
                } else if (errors.isEmpty() && !ManualFirewallState.hasPending(prefs)) success = true
            }
            if (!success && errors.isEmpty()) errors["_firewall"] = "Firewall operation could not be verified"
            val fullyResolved = performed && success && errors.isEmpty() && !ManualFirewallState.hasPending(prefs) &&
                ((operation == FirewallOperationKind.ENABLE && ManualFirewallState.intent(prefs)) ||
                    (operation in setOf(FirewallOperationKind.DISABLE, FirewallOperationKind.RECOVER) && !ManualFirewallState.intent(prefs)))
            runCatching { ManualFirewallState.recordRetryability(prefs, errors, fullyResolved) }.onFailure {
                errors["_policy"] = "Firewall retry state could not be persisted [POLICY_STORE_FAILED]"
            }
            val snapshot = errors.toMap()
            lastOperationErrors = snapshot
            val after = PerUidFirewall.helperDiagnostics(context)
            val journal = PerUidFirewall.journalStatus(context)
            val requested = ManualFirewallState.requestedKeys(prefs)
            val verified = ManualFirewallState.verifiedKeys(prefs)
            val pending = ManualFirewallState.pendingBlocks(prefs) + ManualFirewallState.pendingAllows(prefs)
            val watcher = ForegroundTaskWatcher.diagnosticSnapshot()
            val receipt = FirewallOperationReceipt(operation, backend, success, snapshot,
                runCatching { loadFirewallEnabled(prefs) }.getOrDefault(true),
                runCatching { ManualFirewallState.intent(prefs) }.getOrDefault(true),
                PerUidFirewall.hasRecoveryState(context),
                runCatching { FreezeFirewall.protectionOwners(context).isNotEmpty() }.getOrDefault(true),
                ForegroundTaskWatcher.isActive,
                protection = ManualFirewallState.protection(prefs),
                requestedCount = requested.size, verifiedCount = verified.intersect(requested).size,
                pendingCount = pending.size, durationMs = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0),
                helper = FirewallHelperDiagnostics.from(before, after),
                journalRecords = journal.recordCount, journalPending = journal.pendingCount,
                journalManual = journal.manualCount, journalAutomatic = journal.automaticCount,
                pendingChain = ManualFirewallState.pendingChain(prefs).isNotEmpty(),
                pendingBlockCount = ManualFirewallState.pendingBlocks(prefs).size,
                pendingAllowCount = ManualFirewallState.pendingAllows(prefs).size,
                watcherRestarts = ForegroundTaskWatcher.restartCount,
                watcherSampleAgeMs = ForegroundTaskWatcher.lastSampleAt.takeIf { it > 0 }
                    ?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0) },
                pendingDiagnostics = ManualFirewallState.pendingDiagnostics(prefs), skippedNotInstalled = absent,
                watcherObservationOnly = watcher.optBoolean("observationOnly", false),
                watcherStatus = watcher.optString("status"),
                watcherFallbackSampleAgeMs = watcher.optLong("fallbackSampleAgeMs", -1).takeIf { it >= 0 },
                watcherLifecycleCounts = listOf("startAttempts", "plannedStarts", "recoveryAttempts", "successfulSubscriptions",
                    "failedStarts", "cancelledStarts", "binderInvalidations", "subscriptionFailures")
                    .associateWith { watcher.optInt(it, -1) })
            ManualFirewallState.recordDiagnostic(prefs, receipt,
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1), SystemClock.elapsedRealtime())
            if (operation != FirewallOperationKind.RECONCILE && ManualFirewallState.hasPending(prefs)) FirewallReconciler.request(context)
            receipt
        }
    }

    private fun requireReady(context: Context, errors: MutableMap<String, String>): Boolean {
        val error = backendReadyError(context)
        if (error == 0) {
            ManualFirewallState.recordBackendReady(context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE))
            return true
        }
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
        val enabled = !FirewallControlRequests.hasPendingProfile(prefs) &&
            ManualFirewallState.intent(prefs) && loadFirewallEnabled(prefs)
        val mode = firewallMode(prefs)
        // New-app automation is not explicit consent to target a shared system UID.
        val implicitEligible = PerUidFirewall.resolveUid(context, packageName)
            ?.let { AppIds.isImplicitlyBlockable(it) } == true
        val autoFirewalled = enabled && implicitEligible &&
            prefs.getBoolean(MainActivity.KEY_AUTO_FIREWALL_NEW_APPS, false) &&
            mode != FirewallMode.WHITELIST
        if (autoFirewalled) {
            TimedFirewallPauses.withSelectionEdit {
                val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet())?.toMutableSet() ?: mutableSetOf()
                if (selected.add(packageName)) {
                    prefs.edit()
                        .putStringSet(MainActivity.KEY_SELECTED_APPS, selected)
                        .putInt(MainActivity.KEY_SELECTED_COUNT, selected.size)
                        .apply()
                }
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
        if (FirewallControlRequests.hasPendingProfile(prefs) || !ManualFirewallState.intent(prefs) || !loadFirewallEnabled(prefs) ||
            (firewallMode(prefs) != FirewallMode.WHITELIST && key !in selected)) return
        context.sendBroadcast(Intent(context, FirewallControlReceiver::class.java).apply {
            action = MainActivity.ACTION_FIREWALL_CONTROL
            putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, true)
            putExtra(FirewallControlReceiver.EXTRA_REAPPLY_PACKAGE, key.orEmpty())
        })
    }

    /** A delayed package event must not turn the manual firewall back on after an explicit stop. */
    suspend fun refreshEnabled(context: Context, prefs: SharedPreferences, key: String): Boolean {
        return performOperation(context, prefs, FirewallOperationKind.REAPPLY) { errors ->
            enableLocked(context, prefs, errors, reapplyKey = key)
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

    suspend fun toggleResult(context: Context, prefs: SharedPreferences, enable: Boolean,
        onlyIfRequested: Boolean = false, profile: Profile? = null): FirewallOperationReceipt =
        toggleRequestedOperation(context, prefs, enable, onlyIfRequested, profile)

    /** Inversion belongs to the mutation transaction, so queued clicks cannot use a stale UI state. */
    suspend fun toggleRequestedResult(context: Context, prefs: SharedPreferences): FirewallOperationReceipt =
        toggleRequestedOperation(context, prefs, requested = null, onlyIfRequested = false)

    private suspend fun toggleRequestedOperation(context: Context, prefs: SharedPreferences, requested: Boolean?,
        onlyIfRequested: Boolean, profile: Profile? = null): FirewallOperationReceipt {
        var target: Boolean? = null
        val initialKind = when (requested) {
            true -> FirewallOperationKind.ENABLE
            false -> FirewallOperationKind.DISABLE
            null -> FirewallOperationKind.DELTA
        }
        return performOperation(context, prefs, initialKind, prepare = prepare@{
            if (onlyIfRequested && FirewallControlRequests.hasPendingProfile(prefs)) return@prepare null
            if (profile != null) {
                check(requested == true && !onlyIfRequested) { "Profile activation requires an explicit On" }
                TimedFirewallPauses.cancelAllForProfile(prefs)
                // Selection and enable belong to the original queued request. Applying the snapshot
                // must not rewrite a profile that the user has edited or deleted while it was waiting.
                ProfilesStore.writeSelectionFromProfile(context, profile, updateStoredProfile = false)
            }
            target = ManualFirewallState.prepareToggle(prefs, requested, onlyIfRequested)
            target?.let { enable ->
                ManualFirewallState.recordBoot(context, prefs)
                if (enable) FirewallOperationKind.ENABLE else FirewallOperationKind.DISABLE
            }
        }) { errors ->
            when (target) {
                true -> enableLocked(context, prefs, errors)
                false -> disableLocked(context, prefs, errors)
                null -> true
            }
        }
    }

    /** Recheck intent under the mutation lock; a delayed boot callback cannot undo an explicit stop. */
    suspend fun resumeAfterBootResult(context: Context, prefs: SharedPreferences): FirewallOperationReceipt =
        performOperation(context, prefs, FirewallOperationKind.REAPPLY) { errors ->
            if (FirewallControlRequests.hasPendingProfile(prefs) || !ManualFirewallState.intent(prefs) ||
                !ManualFirewallState.autoStartAllowed(context, prefs)) true
            else enableLocked(context, prefs, errors)
        }

    suspend fun toggle(context: Context, prefs: SharedPreferences, enable: Boolean, onlyIfRequested: Boolean = false): Boolean {
        val receipt = toggleResult(context, prefs, enable, onlyIfRequested)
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
                loadFirewallEnabled(prefs) || ManualFirewallState.intent(prefs),
                PerUidFirewall.hasRecoveryState(context), FreezeFirewall.protectionOwners(context).isNotEmpty(),
                ForegroundTaskWatcher.isActive)
            if (!eligible) {
                errors["_recovery"] = "[RECOVERY_REFUSED] Protection or recovery state changed; no rules were changed"
                false
            } else if (!requireReady(context, errors)) false
            else disableLocked(context, prefs, errors)
        }

    suspend fun applyDelta(
        context: Context, prefs: SharedPreferences, keys: List<String>, block: Boolean,
        syncSelection: Boolean = false, onlyIfRequested: Boolean = false
    ): Boolean = deltaResult(context, prefs, keys, block, syncSelection, onlyIfRequested).success

    suspend fun deltaResult(
        context: Context, prefs: SharedPreferences, keys: List<String>, block: Boolean,
        syncSelection: Boolean = false, onlyIfRequested: Boolean = false,
        admissionCheck: (() -> Boolean)? = null
    ): FirewallOperationReceipt = performOperation(context, prefs, FirewallOperationKind.DELTA) { errors ->
        if (admissionCheck?.invoke() == false) return@performOperation true
        if (onlyIfRequested && (FirewallControlRequests.hasPendingProfile(prefs) || !ManualFirewallState.intent(prefs)))
            return@performOperation true
        if (!onlyIfRequested) TimedFirewallPauses.cancelForExplicitEdit(context, keys)
        val candidates = keys.map { AppKey.normalize(it) }.flatMap { sharedUidKeys(context, it) }.distinct()
            .filterNot { isSelfOrBackend(context, it) }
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
        val requested = if (block && syncSelection) modeAdapted(context, prefs, targets) else targets
        val blocks = if (block) requested.toSet() else emptySet()
        val allows = if (block) emptySet() else requested.toSet()
        ManualFirewallState.recordBoot(context, prefs)
        ManualFirewallState.recordRequest(prefs, blocks, allows, intent = if (block && syncSelection) true else null)
        // Selection records the user's choice even when discovery or readback is temporarily unavailable.
        if (syncSelection) writeSelection(prefs, targets, block)
        if (block) ManualFirewallState.requestChain(prefs, true)
        if (!requireReady(context, errors)) return@performOperation false
        val protected = if (block) emptySet() else automaticProtectedKeys(context, prefs)
        val cancelled = cancelUnownedAllows(context, allows - protected)
        val toApply = FirewallDeltaPolicy.mutableTargets(requested, protected, cancelled)
        val executor = ShellExecutorProvider.forContext(context)
        if (block) {
            val chain = executor.exec(FirewallCommands.CHAIN3_ENABLE)
            if (!chain.success) {
                errors["_chain3"] = detail(chain)
                return@performOperation false
            }
            ManualFirewallState.verifyChain(prefs)
        }
        val applied = if (block) applyPendingBlocks(context, prefs, executor, toApply.toSet(), errors) else {
            val results = executor.execBatch(FirewallCommands.unblockAll(toApply))
            logFailures(errors, toApply, results)
            toApply.filterIndexed { index, _ -> results.getOrNull(index)?.isEffectivelySuccess == true }.toSet()
        }
        ManualFirewallState.recordResults(prefs, blocks, allows,
            if (block) applied else emptySet(), if (block) emptySet() else applied + cancelled + allows.intersect(protected))
        val active = (loadActivePackages(prefs) - requested.toSet()) +
            (if (block) applied else emptySet()) + FreezeFirewall.verifiedProtection(context, prefs)
        saveActivePackages(prefs, active)
        if (block && syncSelection && !loadFirewallEnabled(prefs) &&
            (applied.isNotEmpty() || (toApply.isEmpty() && firewallMode(prefs).allowsDynamicSelection()))) {
            saveFirewallEnabled(context, prefs, true)
        }
        if (!block && !ManualFirewallState.intent(prefs) && FreezeFirewall.protectionOwners(context).isEmpty()) {
            ManualFirewallState.requestChain(prefs, false)
            val cleanup = executor.exec(FirewallCommands.CHAIN3_DISABLE)
            if (!cleanup.success) {
                errors["_chain3"] = detail(cleanup)
                return@performOperation false
            }
            ManualFirewallState.verifyChain(prefs)
        }
        applied.size == toApply.size
    }

    suspend fun setBlockScope(context: Context, prefs: SharedPreferences, key: String, scope: String?): Boolean =
        scopeResult(context, prefs, key, scope).success

    suspend fun scopeResult(context: Context, prefs: SharedPreferences, key: String, scope: String?): FirewallOperationReceipt =
        scopesResult(context, prefs, listOf(key), scope)

    /** One scope transaction and one batch of UID operations for all selected apps. */
    suspend fun scopesResult(context: Context, prefs: SharedPreferences, keys: Collection<String>, scope: String?): FirewallOperationReceipt =
        performOperation(context, prefs, FirewallOperationKind.SCOPE) { errors ->
            if (scope != null && scope != MainActivity.KEY_MOBILE_ONLY_APPS) {
                errors["_scope"] = "Independent network scope is unavailable [UID_CAPABILITY_UNAVAILABLE]"
                return@performOperation false
            }
            if (scope == MainActivity.KEY_MOBILE_ONLY_APPS && !PerUidFirewall.supportsMobileOnly(context)) {
                errors["_scope"] = "Metered-network rules require Android 13 [UID_CAPABILITY_UNAVAILABLE]"
                return@performOperation false
            }
            val perCopy = MultiUserApps.isEnabled(context)
            val selectedKeys = keys.mapTo(linkedSetOf()) {
                if (perCopy) AppKey.normalize(it) else AppKey.packageOf(it)
            }
            if (selectedKeys.isEmpty()) return@performOperation true
            fun selected(key: String): Boolean =
                (if (perCopy) AppKey.normalize(key) else AppKey.packageOf(key)) in selectedKeys
            val protected = automaticProtectedKeys(context, prefs)
            val protectedSelection = protected.filter(::selected)
            if (protectedSelection.isNotEmpty()) {
                protectedSelection.forEach { errors[it] = "Automatic protection owns this rule" }
                return@performOperation false
            }
            // An explicit Off admitted while this operation was queued must not acquire
            // replacement denies. The saved scope may still change for the next enable.
            val affected = FirewallScopePolicy.migrationTargets(ManualFirewallState.intent(prefs),
                ManualFirewallState.requestedKeys(prefs), ManualFirewallState.pendingBlocks(prefs),
                ManualFirewallState.pendingAllows(prefs)).filter(::selected).toSet()
            if (affected.any { it in protected }) {
                affected.filter { it in protected }.forEach { errors[it] = "Automatic protection owns this scope" }
                return@performOperation false
            }
            if (affected.isNotEmpty() && !scopeChangeIsIsolated(context, prefs, affected, errors)) return@performOperation false
            // A scope edit supersedes a pause, but does not silently reselect an app the UI shows as paused.
            TimedFirewallPauses.cancelForExplicitEdit(context, selectedKeys)
            ManualFirewallState.recordBoot(context, prefs)
            ManualFirewallState.recordScopeRequests(prefs, selectedKeys, scope, affected)
            if (affected.isEmpty()) return@performOperation true
            ManualFirewallState.requestChain(prefs, true)
            if (!requireReady(context, errors)) return@performOperation false
            val executor = ShellExecutorProvider.forContext(context)
            val chain = executor.exec(FirewallCommands.CHAIN3_ENABLE)
            if (!chain.success) { errors["_chain3"] = detail(chain); return@performOperation false }
            ManualFirewallState.verifyChain(prefs)
            val verified = applyPendingBlocks(context, prefs, executor, affected, errors)
            ManualFirewallState.recordResults(prefs, affected, emptySet(), verified, emptySet())
            saveActivePackages(prefs, (loadActivePackages(prefs) - affected) + verified + FreezeFirewall.verifiedProtection(context, prefs))
            verified.size == affected.size
        }

    private fun modeAdapted(context: Context, prefs: SharedPreferences, keys: List<String>): List<String> =
        FirewallTargets.effectiveBlockList(
            firewallMode(prefs),
            keys,
            ScreenLockModeReceiver.isDeviceLocked(context),
            FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        )

    private fun writeSelection(prefs: SharedPreferences, selection: List<String>, block: Boolean) {
        TimedFirewallPauses.withSelectionEdit {
            val selected = FirewallDeltaPolicy.selection(prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty(),
                selection, block, firewallMode(prefs) == FirewallMode.WHITELIST)
            check(prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, selected)
                .putInt(MainActivity.KEY_SELECTED_COUNT, selected.size).commit()) {
                "Could not persist selected apps [POLICY_STORE_FAILED]"
            }
        }
    }

    /** Pause exactly one manual selection; aliases and independent owners never lose their claim. */
    suspend fun timedPauseResult(context: Context, prefs: SharedPreferences, key: String,
        durationMs: Long): FirewallOperationReceipt = performOperation(context, prefs, FirewallOperationKind.DELTA) { errors ->
        val target = AppKey.normalize(key)
        val mode = firewallMode(prefs)
        val selected = loadSelectedApps(context, prefs).toSet()
        val savedSelection = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty().toSet()
        val boot = TimedFirewallPauses.boot(context)
        if (durationMs !in TimedFirewallPauses.MIN_DURATION_MS..TimedFirewallPauses.MAX_DURATION_MS ||
            AppKey.isSecondary(target) || mode in setOf(FirewallMode.WHITELIST, FirewallMode.FOCUS_TRACKER) ||
            target !in selected || !ManualFirewallState.intent(prefs) || FirewallControlRequests.hasPendingProfile(prefs) ||
            boot < 0 || prefs.getInt(ManualFirewallState.KEY_BOOT, -2) != boot ||
            target !in ManualFirewallState.verifiedKeys(prefs) || target !in FreezeFirewall.activeKeys(context)) {
            errors[target] = "A current verified manual rule in this Android user is required for a timed pause [UID_CAPABILITY_UNAVAILABLE]"
            return@performOperation false
        }
        val leases = TimedFirewallPauses.records(prefs)
        if (target in leases) {
            errors[target] = "This app already has a pause or restoration request [UID_RULE_CONFLICT]"
            return@performOperation false
        }
        val identity = TimedFirewallPauses.installation(context, target)
        if (identity == null) {
            errors[target] = "Installation identity could not be confirmed [PACKAGE_STATE_UNAVAILABLE]"
            return@performOperation false
        }
        val aliases = PerUidFirewall.foregroundGroup(context, identity.first).toSet()
        if (target !in aliases || aliases.any { it in ManualFirewallState.pendingScopes(prefs) }) {
            errors[target] = "Shared UID scope must be settled before pausing [UID_RULE_CONFLICT]"
            return@performOperation false
        }
        if (!requireReady(context, errors)) return@performOperation false
        val now = SystemClock.elapsedRealtime()
        val lease = TimedFirewallPausePolicy.Record(target, identity.first, identity.second,
            TimedFirewallPauses.policy(context, prefs, target), now, now + durationMs, boot)
        TimedFirewallPauses.ensureScheduled(context, target, durationMs)
        val accepted = TimedFirewallPauses.withSelectionEdit {
            if (savedSelection != prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty() ||
                lease.policy != TimedFirewallPauses.policy(context, prefs, target) || !ManualFirewallState.intent(prefs) ||
                FirewallControlRequests.hasPendingProfile(prefs)) false
            else {
                TimedFirewallPauses.save(prefs, TimedFirewallPauses.records(prefs) + (target to lease), savedSelection - target)
                true
            }
        }
        if (!accepted) {
            errors[target] = "Selection or policy changed while admitting the timed pause [UID_RULE_CONFLICT]"
            return@performOperation false
        }
        val completed = finishTimedPauseLocked(context, prefs, lease, errors)
        TimedFirewallPauses.records(prefs)[target]?.let { TimedFirewallPauses.scheduleInProcess(context, it) }
        notifyProfileSurfaces(context)
        completed
    }

    /** A null key resumes only expired/interrupted leases; an explicit key resumes that pause now. */
    suspend fun resumeTimedPausesResult(context: Context, prefs: SharedPreferences,
        key: String? = null): FirewallOperationReceipt = performOperation(context, prefs, FirewallOperationKind.RECONCILE) { errors ->
        recoverTimedPausesLocked(context, prefs, errors, key?.let(AppKey::normalize))
    }

    private suspend fun recoverTimedPausesLocked(context: Context, prefs: SharedPreferences,
        errors: MutableMap<String, String>, forceKey: String? = null): Boolean {
        if (FirewallControlRequests.hasPendingProfile(prefs)) return true
        val leases = TimedFirewallPauses.records(prefs).values.filter { forceKey == null || it.key == forceKey }
        for (record in leases) {
            if (record.phase != TimedFirewallPausePolicy.Phase.RESTORING &&
                record.key in loadSelectedApps(context, prefs)) {
                // A newly selected app is explicit policy, even when a legacy entry point bypassed the queue.
                TimedFirewallPauses.remove(prefs, record.key)
                continue
            }
            val identity = TimedFirewallPauses.installation(context, record.key)
            val action = TimedFirewallPausePolicy.action(record, TimedFirewallPauses.boot(context), SystemClock.elapsedRealtime(),
                TimedFirewallPauses.policy(context, prefs, record.key), identity?.second, forceKey == record.key)
            when (action) {
                TimedFirewallPausePolicy.Action.KEEP_PAUSED -> TimedFirewallPauses.scheduleInProcess(context, record)
                TimedFirewallPausePolicy.Action.FINISH_PAUSE -> finishTimedPauseLocked(context, prefs, record, errors)
                TimedFirewallPausePolicy.Action.RESTORE -> restoreTimedPauseLocked(context, prefs, record, errors)
                TimedFirewallPausePolicy.Action.POLICY_CHANGED -> {
                    // New settings supersede the old lease; never restore a previous profile or scope.
                    TimedFirewallPauses.update(prefs, record.copy(phase = TimedFirewallPausePolicy.Phase.POLICY_CHANGED))
                    errors[record.key] = "Policy changed; choose a new app rule to replace the old pause [UID_RULE_CONFLICT]"
                }
                TimedFirewallPausePolicy.Action.WAIT_FOR_IDENTITY ->
                    errors[record.key] = "Timed pause restoration awaits installation identity [PACKAGE_STATE_UNAVAILABLE]"
                TimedFirewallPausePolicy.Action.IDENTITY_CHANGED -> {
                    TimedFirewallPauses.update(prefs, record.copy(phase = TimedFirewallPausePolicy.Phase.IDENTITY_CHANGED))
                    errors[record.key] = "Installation changed; old timed pause cannot affect its replacement [UID_UNRESOLVED]"
                }
            }
        }
        if (leases.isNotEmpty()) notifyProfileSurfaces(context)
        return errors.isEmpty()
    }

    private suspend fun finishTimedPauseLocked(context: Context, prefs: SharedPreferences,
        record: TimedFirewallPausePolicy.Record, errors: MutableMap<String, String>): Boolean {
        if (!TimedFirewallPauses.current(context, prefs, record)) return true
        if (record.expired(TimedFirewallPauses.boot(context), SystemClock.elapsedRealtime()))
            return restoreTimedPauseLocked(context, prefs, record, errors)
        val aliases = PerUidFirewall.foregroundGroup(context, record.uid).toSet()
        if (record.key !in aliases) {
            errors[record.key] = "Shared UID identity could not be confirmed [PACKAGE_STATE_UNAVAILABLE]"
            return false
        }
        val selected = loadSelectedApps(context, prefs).toSet()
        if (record.key in selected) {
            // A newer explicit selection is stronger than a delayed pause callback.
            TimedFirewallPauses.remove(prefs, record.key)
            return true
        }
        ManualFirewallState.recordRequest(prefs, emptySet(), setOf(record.key))
        if (!requireReady(context, errors)) return false
        // Recheck identity immediately before the existing journal's own identity/readback guards.
        if (TimedFirewallPauses.installation(context, record.key)?.second != record.installation) {
            errors[record.key] = "Installation identity changed during timed pause [UID_UNRESOLVED]"
            return false
        }
        if (!TimedFirewallPauses.current(context, prefs, record)) return true
        val mayRelease = TimedFirewallPausePolicy.mayRelease(aliases, loadSelectedApps(context, prefs).toSet(),
            FreezeFirewall.protectionOwners(context))
        if (mayRelease) {
            val result = ShellExecutorProvider.forContext(context).exec(FirewallCommands.unblock(record.key))
            if (!result.isEffectivelySuccess) { errors[record.key] = detail(result); return false }
        }
        ManualFirewallState.recordResults(prefs, emptySet(), setOf(record.key), emptySet(), setOf(record.key))
        saveActivePackages(prefs, (loadActivePackages(prefs) - record.key) + FreezeFirewall.verifiedProtection(context, prefs))
        TimedFirewallPauses.update(prefs, record.copy(phase = TimedFirewallPausePolicy.Phase.PAUSED))
        return true
    }

    private suspend fun restoreTimedPauseLocked(context: Context, prefs: SharedPreferences,
        record: TimedFirewallPausePolicy.Record, errors: MutableMap<String, String>): Boolean {
        if (!TimedFirewallPauses.current(context, prefs, record)) return true
        val identity = TimedFirewallPauses.installation(context, record.key)
        if (identity == null || identity.second != record.installation || identity.first != record.uid) {
            errors[record.key] = "Timed pause restoration awaits its original installation [UID_UNRESOLVED]"
            return false
        }
        val restoring = record.copy(phase = TimedFirewallPausePolicy.Phase.RESTORING)
        if (!TimedFirewallPauses.current(context, prefs, record) || !TimedFirewallPauses.update(prefs, restoring)) return true
        if (!ManualFirewallState.intent(prefs)) {
            // Restore the setting without turning an explicit Off or disabled boot policy back on.
            TimedFirewallPauses.completeRestoration(context, prefs, record)
            return true
        }
        ManualFirewallState.recordBoot(context, prefs)
        val blocks = modeAdapted(context, prefs, listOf(record.key)).toSet()
        ManualFirewallState.recordRequest(prefs, blocks, if (blocks.isEmpty()) setOf(record.key) else emptySet())
        if (blocks.isEmpty()) {
            val aliases = PerUidFirewall.foregroundGroup(context, record.uid).toSet()
            if (record.key !in aliases) {
                errors[record.key] = "Shared UID identity could not be confirmed [PACKAGE_STATE_UNAVAILABLE]"
                return false
            }
            if (!requireReady(context, errors)) return false
            if (TimedFirewallPauses.installation(context, record.key)?.second != record.installation) {
                errors[record.key] = "Installation changed before pause restoration [UID_UNRESOLVED]"
                return false
            }
            if (!TimedFirewallPauses.current(context, prefs, record)) return true
            if (TimedFirewallPausePolicy.mayRelease(aliases, loadSelectedApps(context, prefs).toSet() - record.key,
                    FreezeFirewall.protectionOwners(context))) {
                val result = ShellExecutorProvider.forContext(context).exec(FirewallCommands.unblock(record.key))
                if (!result.isEffectivelySuccess) { errors[record.key] = detail(result); return false }
            }
            ManualFirewallState.recordResults(prefs, emptySet(), setOf(record.key), emptySet(), setOf(record.key))
            TimedFirewallPauses.completeRestoration(context, prefs, record)
            return true
        }
        ManualFirewallState.requestChain(prefs, true)
        if (!requireReady(context, errors)) return false
        val executor = ShellExecutorProvider.forContext(context)
        val chain = executor.exec(FirewallCommands.CHAIN3_ENABLE)
        if (!chain.isEffectivelySuccess) { errors["_chain3"] = detail(chain); return false }
        ManualFirewallState.verifyChain(prefs)
        if (!TimedFirewallPauses.current(context, prefs, record)) return true
        if (!ManualFirewallState.intent(prefs)) {
            // An Off accepted while the chain call suspended wins over this expired lease.
            ManualFirewallState.recordRequest(prefs, emptySet(), setOf(record.key))
            TimedFirewallPauses.completeRestoration(context, prefs, record)
            return true
        }
        if (TimedFirewallPauses.installation(context, record.key)?.second != record.installation) {
            errors[record.key] = "Installation changed before pause restoration [UID_UNRESOLVED]"
            return false
        }
        if (!TimedFirewallPauses.current(context, prefs, record) || !ManualFirewallState.intent(prefs)) return true
        val verified = applyPendingBlocks(context, prefs, executor, blocks, errors)
        ManualFirewallState.recordResults(prefs, blocks, emptySet(), verified, emptySet())
        saveActivePackages(prefs, (loadActivePackages(prefs) - blocks) + verified + FreezeFirewall.verifiedProtection(context, prefs))
        if (verified == blocks) {
            TimedFirewallPauses.completeRestoration(context, prefs, record)
            if (ManualFirewallState.intent(prefs)) saveFirewallEnabled(context, prefs, true)
            return true
        }
        return false
    }

    // stateLock is held by performOperation.
    private suspend fun enableLocked(context: Context, prefs: SharedPreferences,
        errors: MutableMap<String, String>, reapplyKey: String? = null): Boolean {
        val mode = firewallMode(prefs)
        // A failed stop can leave the last verified enabled flag set while cleanup is
        // pending. Package/settings events may refresh only a still-requested policy.
        if (reapplyKey != null && (FirewallControlRequests.hasPendingProfile(prefs) || !ManualFirewallState.intent(prefs) || !loadFirewallEnabled(prefs) ||
                (mode != FirewallMode.WHITELIST && reapplyKey !in loadSelectedApps(context, prefs)))) return true
        val targets = withContext(Dispatchers.Main) { enableTargets(context, prefs) }
        if (targets == null) {
            errors["_firewall"] = "[NO_TARGETS] " + context.getString(R.string.hail_fw_no_apps_selected)
            return false
        }
        val requested = modeAdapted(context, prefs, targets.block).distinct().filterNot { isSelfOrBackend(context, it) }
        // Persist user intent before backend discovery. A failed connection must not lose the request.
        ManualFirewallState.requestChain(prefs, true)
        if (!requireReady(context, errors)) {
            ManualFirewallState.recordRequest(prefs, requested.toSet(), emptySet(), intent = true, replace = true)
            return false
        }
        val executor = ShellExecutorProvider.forContext(context)
        val protected = automaticProtectedKeys(context, prefs)
        val protectedActive = FreezeFirewall.verifiedProtection(context, prefs).intersect(protected)
        val toBlock = requested
        val toAllow = targets.allow.filterNot { isSelfOrBackend(context, it) || it in protected }
        val stale = ((loadActivePackages(prefs) + ManualFirewallState.requestedKeys(prefs) +
            ManualFirewallState.pendingBlocks(prefs) + ManualFirewallState.pendingAllows(prefs)) -
            requested.toSet() - protected).toList()
        val allow = (stale + toAllow).distinct()
        ManualFirewallState.recordRequest(prefs, requested.toSet(), allow.toSet(), intent = true, replace = true)
        val chainResult = executor.exec(FirewallCommands.CHAIN3_ENABLE)
        if (!chainResult.isEffectivelySuccess) {
            errors["_chain3"] = detail(chainResult)
            return false
        }
        ManualFirewallState.verifyChain(prefs)
        val cancelled = cancelUnownedAllows(context, allow.toSet())
        val toClear = allow.filterNot { it in cancelled }
        val cleared = executor.execBatch(FirewallCommands.unblockAll(toClear))
        logFailures(errors, toClear, cleared)
        val verifiedAllows = toClear.filterIndexed { index, _ -> cleared.getOrNull(index)?.isEffectivelySuccess == true }.toSet() + cancelled
        val confirmed = applyPendingBlocks(context, prefs, executor, toBlock.toSet(), errors)
        ManualFirewallState.recordResults(prefs, requested.toSet(), allow.toSet(), confirmed, verifiedAllows)
        // Uncertain previous rules remain in the ownership journal, but are not advertised as verified.
        saveActivePackages(prefs, confirmed + protectedActive)
        if (ManualFirewallActivationPolicy.shouldEnable(mode, requested, confirmed)) {
            saveFirewallEnabled(context, prefs, true)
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
        val toUnblock = (loadActivePackages(prefs) + ManualFirewallState.requestedKeys(prefs) +
            ManualFirewallState.pendingBlocks(prefs) + ManualFirewallState.pendingAllows(prefs)).toMutableSet()
        if (mode.requiresForegroundDetection()) {
            prefs.getString(MainActivity.KEY_SMART_FOREGROUND_APP, null)?.takeIf { it.isNotEmpty() }?.let(toUnblock::add)
        }
        toUnblock.addAll(prefs.getStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty())
        // Cancel pending denies before a reconnect can replay them, even if cleanup is unavailable.
        ManualFirewallState.recordRequest(prefs, emptySet(), toUnblock, intent = false, replace = true)
        ManualFirewallState.requestChain(prefs, false)
        if (!requireReady(context, errors)) return false
        val executor = ShellExecutorProvider.forContext(context)
        val tracked = FreezeFirewall.protectionOwners(context)
        val protected = FreezeFirewall.protectedKeys(context, prefs).toMutableSet()
        tracked.forEach { protected.addAll(sharedUidKeys(context, it)); protected.add(it) }
        val keepAutomatic = tracked.isNotEmpty()
        val cancelled = cancelUnownedAllows(context, toUnblock - protected)
        val targets = if (keepAutomatic)
            toUnblock.filterNot { isSelfOrBackend(context, it) || it in protected || it in cancelled } else emptyList()
        val results = executor.execBatch(FirewallCommands.unblockAll(targets))
        logFailures(errors, targets, results)
        val chainResult = if (keepAutomatic) ShellResult(0, "", "") else executor.exec(FirewallCommands.CHAIN3_DISABLE)
        val chainOk = chainResult.success
        if (!chainOk) errors["_chain3"] = detail(chainResult)
        else ManualFirewallState.verifyChain(prefs)
        val verifiedAllows = if (!keepAutomatic && chainOk) toUnblock else
            targets.filterIndexed { index, _ -> results.getOrNull(index)?.isEffectivelySuccess == true }.toSet() +
                protected.intersect(toUnblock) + cancelled
        ManualFirewallState.recordResults(prefs, emptySet(), toUnblock, emptySet(), verifiedAllows)
        val ok = chainOk && targets.indices.all { results.getOrNull(it)?.isEffectivelySuccess == true }
        if (ok) {
            prefs.edit().putString(MainActivity.KEY_SMART_FOREGROUND_APP, "")
                .putString(ForegroundDetectionService.KEY_PROTECTION_ERROR, "")
                .putStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES, emptySet()).apply()
            saveFirewallEnabled(context, prefs, false)
        }
        saveActivePackages(prefs, FreezeFirewall.verifiedProtection(context, prefs).intersect(protected))
        return ok
    }

    /** Retry only outstanding targets, with current ownership checks; never replay a complete enable. */
    suspend fun reconcileResult(context: Context, prefs: SharedPreferences, retryableOnly: Boolean = false): FirewallOperationReceipt =
        performOperation(context, prefs, FirewallOperationKind.RECONCILE) { errors ->
            // A recovered profile control owns the next selection. Replaying old pending targets
            // first could activate a different profile before its queued snapshot reaches this lock.
            if (FirewallControlRequests.hasPendingProfile(prefs)) return@performOperation true
            recoverTimedPausesLocked(context, prefs, errors)
            val leased = TimedFirewallPauses.records(prefs).keys
            val candidates = if (retryableOnly) ManualFirewallState.retryableKeys(prefs)
                else ManualFirewallState.pendingBlocks(prefs) + ManualFirewallState.pendingAllows(prefs)
            val requestedBlocks = if (ManualFirewallState.intent(prefs)) ManualFirewallState.pendingBlocks(prefs).intersect(candidates)
                .intersect(ManualFirewallState.requestedKeys(prefs)) - leased else emptySet()
            val block = retryTargetsForCurrentPolicy(context, prefs, requestedBlocks)
            val allow = ManualFirewallState.pendingAllows(prefs).intersect(candidates) - leased
            val pendingChain = ManualFirewallState.pendingChain(prefs).takeIf { !retryableOnly || "_chain3" in candidates }.orEmpty()
            if (block.isEmpty() && allow.isEmpty() && pendingChain.isEmpty()) return@performOperation true
            ManualFirewallState.recordAttempt(prefs, block + allow)
            if (!requireReady(context, errors)) return@performOperation false
            prefs.edit().putBoolean(ManualFirewallState.KEY_RECONCILING, true).apply()
            try {
                val protected = automaticProtectedKeys(context, prefs)
                val executor = ShellExecutorProvider.forContext(context)
                if (block.isNotEmpty() || (pendingChain == "ENABLE" && ManualFirewallState.intent(prefs))) {
                    val chain = executor.exec(FirewallCommands.CHAIN3_ENABLE)
                    if (!chain.success) { errors["_chain3"] = detail(chain); return@performOperation false }
                    ManualFirewallState.verifyChain(prefs)
                }
                val cancelled = cancelUnownedAllows(context, allow - protected)
                val safeAllow = allow.filterNot { it in protected || it in cancelled || isSelfOrBackend(context, it) }
                val clearResults = executor.execBatch(FirewallCommands.unblockAll(safeAllow))
                logFailures(errors, safeAllow, clearResults)
                val cleared = safeAllow.filterIndexed { index, _ -> clearResults.getOrNull(index)?.isEffectivelySuccess == true }.toSet() + allow.intersect(protected) + cancelled
                val blocks = block.filterNot { isSelfOrBackend(context, it) }.toSet()
                val verified = applyPendingBlocks(context, prefs, executor, blocks, errors)
                ManualFirewallState.recordResults(prefs, block, allow, verified, cleared)
                val current = (loadActivePackages(prefs) - block - allow) + verified + FreezeFirewall.verifiedProtection(context, prefs)
                saveActivePackages(prefs, current)
                if (ManualFirewallState.intent(prefs) && (verified.isNotEmpty() ||
                    (pendingChain == "ENABLE" && firewallMode(prefs).allowsDynamicSelection() &&
                        ManualFirewallState.requestedKeys(prefs).isEmpty()))) saveFirewallEnabled(context, prefs, true)
                if (!ManualFirewallState.intent(prefs) && ManualFirewallState.pendingBlocks(prefs).isEmpty() &&
                    ManualFirewallState.pendingAllows(prefs).isEmpty()) {
                    if (FreezeFirewall.protectionOwners(context).isEmpty()) {
                        ManualFirewallState.requestChain(prefs, false)
                        val cleanup = executor.exec(FirewallCommands.CHAIN3_DISABLE)
                        if (!cleanup.success) { errors["_chain3"] = detail(cleanup); return@performOperation false }
                    }
                    ManualFirewallState.verifyChain(prefs)
                    saveFirewallEnabled(context, prefs, false)
                }
                errors.isEmpty()
            } finally {
                prefs.edit().putBoolean(ManualFirewallState.KEY_RECONCILING, false).apply()
            }
        }

    private suspend fun automaticProtectedKeys(context: Context, prefs: SharedPreferences): Set<String> {
        val protected = FreezeFirewall.protectedKeys(context, prefs).toMutableSet()
        FreezeFirewall.protectionOwners(context).forEach { protected.addAll(sharedUidKeys(context, it)); protected.add(it) }
        return protected
    }

    /** Cancel only requests proven never applied; this does not clear or verify a kernel rule. */
    private suspend fun cancelUnownedAllows(context: Context, allows: Set<String>): Set<String> =
        PerUidFirewall.unownedRequestKeys(context, allows)

    private suspend fun applyPendingBlocks(context: Context, prefs: SharedPreferences, executor: ShellExecutor,
        targets: Set<String>, errors: MutableMap<String, String>): Set<String> {
        val scoped = targets.intersect(ManualFirewallState.pendingScopes(prefs))
        val protected = if (scoped.isEmpty()) emptySet() else automaticProtectedKeys(context, prefs)
        // A batch can deliberately migrate all selected aliases of a shared UID.
        // Splitting this admission into singleton checks would reject each sibling.
        // If any target cannot be admitted, retain the entire scoped batch for recovery.
        val isolated = if (scoped.isEmpty() || scopeChangeIsIsolated(context, prefs, scoped, errors)) scoped else emptySet()
        val clearTargets = (isolated - protected).toList()
        scoped.intersect(protected).forEach { errors[it] = "Automatic freeze protection owns this scope" }
        val cleared = executor.execBatch(FirewallCommands.unblockAll(clearTargets))
        logFailures(errors, clearTargets, cleared)
        val ready = (targets - scoped) + clearTargets.filterIndexed { index, _ -> cleared.getOrNull(index)?.isEffectivelySuccess == true }
        val blockTargets = ready.toList()
        val results = executor.execBatch(FirewallCommands.blockAll(blockTargets))
        logFailures(errors, blockTargets, results)
        return blockTargets.filterIndexed { index, _ -> results.getOrNull(index)?.isEffectivelySuccess == true }.toSet()
    }

    /** Clearing a UID during a scope change cannot release another manual alias's policy. */
    private suspend fun scopeChangeIsIsolated(context: Context, prefs: SharedPreferences, targets: Set<String>,
        errors: MutableMap<String, String>): Boolean {
        val claims = ManualFirewallState.requestedKeys(prefs) + ManualFirewallState.verifiedKeys(prefs) +
            ManualFirewallState.pendingBlocks(prefs) + loadActivePackages(prefs)
        var isolated = true
        for (key in targets) {
            val aliases = PerUidFirewall.foregroundGroup(context, key)
            if (aliases.isEmpty()) {
                errors[key] = "Shared UID group could not be verified [UID_READBACK_UNAVAILABLE]"
                isolated = false
            } else if (!FirewallScopePolicy.isIsolated(aliases.toSet(), targets, claims)) {
                errors[key] = "A sibling app still owns this UID scope [UID_RULE_CONFLICT]"
                isolated = false
            }
        }
        return isolated
    }

    private suspend fun retryTargetsForCurrentPolicy(context: Context, prefs: SharedPreferences, targets: Set<String>): Set<String> {
        if (targets.isEmpty()) return targets
        var current = modeAdapted(context, prefs, targets.toList()).toSet()
        if (firewallMode(prefs).requiresForegroundDetection()) {
            val temporary = prefs.getStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty()
            val exemptions = temporary.flatMap { sharedUidKeys(context, it) }.toMutableSet()
            val foreground = ForegroundTaskProbe.query(context)
            if (foreground != null && PerUidFirewall.canTemporarilyAllow(context, foreground)) exemptions.addAll(sharedUidKeys(context, foreground))
            current = current - exemptions
        }
        return current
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

    /** Changing an active backend is not a reconnect. Keep its ownership intact. */
    fun backendChangeLocked(context: Context, prefs: SharedPreferences): Boolean = runCatching {
        prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false) ||
            loadFirewallEnabled(prefs) || ManualFirewallState.intent(prefs) || ManualFirewallState.hasPending(prefs) ||
            FreezeFirewall.owners(prefs).isNotEmpty() || PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isNotEmpty() ||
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

    fun setWorkingMode(prefs: SharedPreferences, mode: WorkingMode): Boolean =
        prefs.edit().putString(MainActivity.KEY_WORKING_MODE, mode.name).commit()

    private fun backendReadyError(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return R.string.hail_fw_android11_unsupported_message
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val mode = prefs.getString(MainActivity.KEY_WORKING_MODE, "SHIZUKU") ?: "SHIZUKU"
        return when (mode) {
            "ROOT" -> if (RootShellExecutor.hasRootAccess()) 0 else R.string.hail_fw_root_not_found_message
            "LADB" -> if (PersistentDaemonManager(context).isDaemonRunning()) 0 else R.string.hail_fw_daemon_not_running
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
