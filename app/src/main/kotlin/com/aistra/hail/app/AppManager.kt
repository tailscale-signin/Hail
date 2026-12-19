package com.aistra.hail.app

import android.content.Intent
import android.os.Build
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.utils.FirewallDebugSnapshot
import com.aistra.hail.firewall.utils.FreezeFirewallReconcileResult
import kotlinx.coroutines.NonCancellable
import android.content.ActivityNotFoundException
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.aistra.hail.HailApp.Companion.app
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import com.aistra.hail.R
import com.aistra.hail.BuildConfig
import com.aistra.hail.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.lang.reflect.InvocationTargetException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

object AppManager {
    val lockScreen: Boolean
        get() = with(HailData.workingMode) {
            when {
                startsWith(HailData.OWNER) -> HPolicy.lockScreen
                startsWith(HailData.DHIZUKU) -> HDhizuku.lockScreen
                startsWith(HailData.SU) || startsWith(HailData.JAILBREAK) -> HShell.lockScreen
                startsWith(HailData.SHIZUKU) -> HShizuku.lockScreen
                else -> false
            }
        }

    private val mutations = PriorityMutationGate()
    private val automaticFreezeRestrictions = AutomaticFreezeRestrictions()
    private val undoState = FreezeUndoState()
    private const val UNDO_SOURCE = "undo_explicit_freeze"
    private fun undoContextRevision() = "${HailData.workingMode}:${HailData.rebootSafeFreezing}"
    private fun savedProtection() = if (Build.VERSION.SDK_INT >= 30) runCatching {
        com.aistra.hail.firewall.utils.ProtectionSnapshots.saved(app)
    }.getOrNull() else null
    private fun undoPolicyRevision(pkg: String, snapshot: com.aistra.hail.firewall.utils.ProtectionSnapshot?): String =
        if (Build.VERSION.SDK_INT < 30) "no_network_backend" else snapshot
            ?.target(com.aistra.hail.firewall.utils.AppKey.of(HPackages.myUserId, pkg))?.policyRevision.orEmpty()
    private fun undoIdentity(pkg: String): FreezeUndoState.Identity? = runCatching {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(pkg, HPackages.INSTALLED_FOR_USER)
        val uid = info.applicationInfo?.uid ?: return@runCatching null
        if (uid < 0 || uid / 100000 != HPackages.myUserId || info.firstInstallTime <= 0) null
        else FreezeUndoState.Identity(uid, info.firstInstallTime, info.lastUpdateTime)
    }.getOrNull()

    fun canUndoLastExplicitFreeze(): Boolean = undoState.peek(android.os.SystemClock.elapsedRealtime(),
        ShizukuConnection.state.value.generation) != null

    internal fun invalidateUndo(packages: Set<String>? = null, identityChanged: Boolean = false) =
        undoState.invalidate(packages, identityChanged)
    internal fun schedulingDiagnostics() = mutations.stats()

    /** The receipt is consumed once. Identity, current state and independent policy ownership are rechecked under the gate. */
    suspend fun undoLastExplicitFreeze(): FreezeResult? {
        val receipt = undoState.take(android.os.SystemClock.elapsedRealtime(), ShizukuConnection.state.value.generation)
            ?: return null
        val results = mutableListOf<FreezeResult>()
        try {
            for ((mode, entries) in receipt.entries.groupBy { it.actualMode }) {
                fun compatible(): Boolean {
                    if (!undoState.compatible(receipt, android.os.SystemClock.elapsedRealtime(),
                        ShizukuConnection.state.value.generation, undoContextRevision())) return false
                    val protection = savedProtection()
                    if (Build.VERSION.SDK_INT >= 30 && protection == null) return false
                    return entries.all { undoPolicyRevision(it.packageName, protection) == it.policyRevision }
                }
                fun current() = compatible() && entries.all { entry ->
                    undoIdentity(entry.packageName) == entry.identity &&
                        state(PackageLookup(mode).find(entry.packageName), mode) == AppInfo.State.FROZEN
                }
                if (!withContext(Dispatchers.IO) { current() }) {
                    results += FreezeResult(emptySet(), emptySet(), emptySet(), entries.map { it.packageName }.toSet(),
                        failureReasons = entries.associate { it.packageName to "Undo expired or state/ownership changed" })
                    continue
                }
                val result = changeFrozen(entries.map { it.packageName }, false, includeLabel = false,
                    mode = mode, source = UNDO_SOURCE, installedOnly = true,
                    admissionCheck = { check(compatible()) { "Undo receipt expired or ownership changed" }; true },
                    refreshAdmission = { check(current()) { "Undo state changed while waiting" }; true },
                    beforeApply = { batch, _ ->
                        check(compatible() && entries.filter { it.packageName in batch }.all {
                            undoIdentity(it.packageName) == it.identity &&
                                state(PackageLookup(mode).find(it.packageName), mode) == AppInfo.State.FROZEN
                        }) { "Undo state changed before application" }
                        check(undoState.markSubmitted(receipt, batch)) { "Undo receipt was invalidated before dispatch" }
                    })
                results += result
            }
            return RebootSafeFreeze.combine(results)
        } finally {
            undoState.finish(receipt)
        }
    }

    internal fun invalidateAutomaticFreezeRestriction(packageName: String) =
        automaticFreezeRestrictions.invalidate(packageName)

    internal fun onPackageRemoved(packageName: String) {
        automaticFreezeRestrictions.invalidate(packageName)
        undoState.invalidate(setOf(packageName), identityChanged = true)
        RebootSafeFreeze.forget(setOf(packageName))
        RebootSafeFreeze.forgetDisabledFallbacks(setOf(packageName))
    }

    internal fun automaticFreezeRestriction(packageName: String, mode: String): String? =
        automaticFreezeRestrictions.reason(packageName, mode, android.os.SystemClock.elapsedRealtime())
    private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val changes = changed.asSharedFlow()

    /** Backend reconnects invalidate package availability just like a completed package change. */
    internal fun backendChanged() {
        automaticFreezeRestrictions.clear()
        undoState.invalidate()
        AppMetadataRepository.invalidate()
        changed.tryEmit(Unit)
    }

    fun isAppFrozen(info: ApplicationInfo, mode: String = HailData.workingMode): Boolean = when {
        mode.endsWith(HailData.STOP) -> info.flags and ApplicationInfo.FLAG_STOPPED != 0
        mode == HailData.MODE_SHIZUKU_DISABLE && RebootSafeFreeze.isRecoverableSuspension(info) -> true
        mode.endsWith(HailData.DISABLE) -> !HPackages.UserPackage(info, true).canDisable()
        mode.endsWith(HailData.HIDE) -> HPackages.isHidden(info)
        mode.endsWith(HailData.SUSPEND) -> HTarget.N && info.flags and ApplicationInfo.FLAG_SUSPENDED != 0
        else -> !info.enabled || HPackages.isHidden(info) || (HTarget.N && info.flags and ApplicationInfo.FLAG_SUSPENDED != 0)
    }

    fun state(pkg: HPackages.UserPackage?, mode: String = HailData.workingMode, targetSetting: Int? = null,
              trace: DecisionTrace? = null, name: String? = pkg?.info?.packageName): AppInfo.State {
        val retainedOverride = pkg != null && !pkg.installed && mode == HailData.MODE_SHIZUKU_DISABLE &&
            targetSetting != null && pkg.enabledSetting != null && pkg.info?.let(HPackages::isSystemApp) == true
        if (pkg == null || (!pkg.installed && !retainedOverride)) {
            trace?.event("package_state", name, "installed" to false, "retainedMetadata" to (pkg != null))
            return if (pkg == null) AppInfo.State.NOT_FOUND else AppInfo.State.NOT_INSTALLED
        }
        val frozen = if (targetSetting == null && mode == HailData.MODE_SHIZUKU_DISABLE &&
            pkg.info?.let(RebootSafeFreeze::isRecoverableSuspension) == true) true
        else if (mode.endsWith(HailData.DISABLE)) {
            // The installed inventory carries effective enablement. Read an exact override for a requested change.
            val setting = if (targetSetting == null) pkg.enabledSetting else pkg.setting()
            trace?.event("enabled_setting", name, "beforeSetting" to setting, "requestedSetting" to targetSetting,
                "settingSource" to when {
                    pkg.inferredSetting -> "Effective state inferred from root package inventory"
                    setting != null -> "Android package enabled override"
                    else -> "Only effective ApplicationInfo state is available"
                })
            // Android can reactivate DISABLED_UNTIL_USED on first use. Either explicit request must reach the backend.
            when {
                // Retained metadata can be effectively enabled at DEFAULT. Confirm the explicit
                // stored override, rather than claiming ENABLED without submitting it to Android.
                retainedOverride && targetSetting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ->
                    setting != PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> {
                    trace?.event("transition", name, "reason" to "Disabled until used is temporary")
                    targetSetting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                }
                // 1.13.2 wrote DISABLED_USER even with root. An explicit full disable must repair that older state.
                setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER && targetSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> {
                    trace?.event("transition", name, "reason" to "Privilege allows full disable of a previously user-disabled package")
                    false
                }
                pkg.inferredSetting && targetSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
                // A manifest default is not a durable, explicit user disable.
                setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
                    (targetSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                        targetSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) -> false
                else -> !pkg.canDisable(setting)
            }
        } else pkg.info?.let { isAppFrozen(it, mode) } == true
        trace?.event("package_state", name, "installed" to pkg.installed, "retainedOverride" to retainedOverride,
            "system" to pkg.info?.let(HPackages::isSystemApp),
            "flags" to pkg.info?.flags, "enabled" to pkg.info?.enabled, "classifiedFrozen" to frozen)
        return if (frozen) AppInfo.State.FROZEN else AppInfo.State.UNFROZEN
    }

    suspend fun snapshotFrozenStates(apps: List<AppInfo>): Map<String, Boolean> = mutations.withLock {
        withContext(Dispatchers.IO) {
            val mode = HailData.workingMode
            val lookup = PackageLookup(mode)
            buildMap {
                for (item in apps) {
                    if (item.packageName == BuildConfig.APPLICATION_ID) continue
                    val record = if (apps.size >= 8) lookup.fromInventory(item.packageName, forChange = true) else lookup.find(item.packageName)
                    val current = state(record, mode)
                    if (!current.unavailable) put(item.packageName, current == AppInfo.State.FROZEN)
                }
            }
        }
    }

    suspend fun changeFrozen(packages: Collection<String>, frozen: Boolean, includeLabel: Boolean = true,
                             mode: String = HailData.workingMode, source: String = "app_manager",
                             trace: DecisionTrace? = DecisionLog.change(source, frozen, mode),
                             admissionCheck: (() -> Boolean)? = null,
                             installedOnly: Boolean = false,
                             refreshAdmission: (suspend () -> Boolean)? = null,
                             beforeApply: ((batch: Set<String>, newlyChanged: Set<String>) -> Unit)? = null): FreezeResult {
        // Protect ASUS power controls across manual, bulk, scheduled and API freezes.
        val protected = if (frozen) packages.filter {
            com.aistra.hail.rog.power.AsusPowerProtection.protected(it, com.aistra.hail.rog.RogDevice.isAsus)
        }.toSet() else emptySet()
        if (protected.isNotEmpty()) {
            val reason = "ASUS Mobile Manager is required for X Mode and Ultra Durable"
            protected.forEach { trace?.skipped(it, reason) }
            val remaining = packages.filterNot { it in protected }
            val refused = FreezeResult(emptySet(), emptySet(), emptySet(), protected,
                failureMessage = reason, failureReasons = protected.associateWith { reason })
            if (remaining.isEmpty()) {
                trace?.complete("FAILED", "protectedPackages" to protected.size)
                return refused
            }
            val result = changeFrozen(remaining, frozen, includeLabel, mode, source, trace,
                admissionCheck, installedOnly, refreshAdmission, beforeApply)
            return RebootSafeFreeze.combine(listOf(result, refused))
        }
        val undoRequest = if (source == UNDO_SOURCE) undoState.currentRevision() else undoState.newRequest()
        val privacyJournal = beforeApply != null || source.startsWith("privacy")
        val undoEntries = if (frozen && !privacyJournal && source != "auto_freeze" &&
            !source.startsWith("privacy") && !source.contains("schedule") && !mode.endsWith(HailData.STOP))
            linkedMapOf<String, FreezeUndoState.Entry>() else null
        val installedTargetsOnly = FreezeCompatibilityRecovery.installedOnly(installedOnly, packages.size, privacyJournal)
        fun complete(result: FreezeResult): FreezeResult {
            val protection = savedProtection()
            if (undoEntries != null && undoEntries.isNotEmpty() && (Build.VERSION.SDK_INT < 30 || protection != null)) {
                val saved = undoEntries.values.map { it.copy(policyRevision = undoPolicyRevision(it.packageName, protection)) }
                undoState.remember(undoRequest, android.os.SystemClock.elapsedRealtime(),
                    ShizukuConnection.state.value.generation, undoContextRevision(), saved)
            }
            result.failureReasons.forEach { (pkg, reason) -> trace?.failure(pkg, "PACKAGE_CHANGE", reason) }
            result.firewallFailures.forEach { (pkg, reason) -> trace?.failure(pkg, "NETWORK_TRANSITION", reason) }
            // A launch can share its trace with an inner thaw. Only the outer freeze request is terminal here.
            if (trace?.action == "freeze" || trace?.action == "unfreeze") {
                val failed = result.failed.size + result.missing.size + result.firewallFailures.size
                val status = when {
                    failed == 0 -> "SUCCESS"
                    result.confirmedInstalledCount > 0 || result.notInstalled.isNotEmpty() -> "PARTIAL"
                    else -> "FAILED"
                }
                trace.complete(status, "changed" to result.changed.size, "unchanged" to result.unchanged.size,
                    "requestedTargets" to packages.distinct().size,
                    "missing" to result.missing.size, "notInstalled" to result.notInstalled.size,
                    "failed" to result.failed.size, "retainedSettings" to result.retainedSettings.size,
                    "firewallFailures" to result.firewallFailures.size,
                    "confirmedInstalled" to result.confirmedInstalledCount,
                    "newlyFrozen" to result.newlyFrozenCount.takeIf { frozen },
                    "recoveryFallbacks" to result.recoveryFallbacks.size,
                    "currentOperationResult" to status,
                    "outstandingProtectionPending" to protection?.pendingKeys?.size,
                    "outstandingProtectionUnsupported" to protection?.unsupportedKeys?.size,
                    "protectionSnapshotAvailable" to (protection != null))
            }
            return result
        }
        try {
            // Privacy ownership requires its exact requested backend, without compatibility routing.
            if (mode != HailData.MODE_SHIZUKU_DISABLE || privacyJournal ||
                (!HailData.rebootSafeFreezing && RebootSafeFreeze.tracked().isEmpty())) {
                trace?.event("freeze_route", null, "requestedMode" to mode, "effectiveBackend" to mode,
                    "reason" to "original_request", "packages" to packages.size)
                return complete(changeFrozenWithMode(packages, frozen, includeLabel, mode, source, trace,
                    admissionCheck, installedTargetsOnly, refreshAdmission, beforeApply, undoEntries = undoEntries))
            }
            val routes = withContext(Dispatchers.IO) {
                val tracked = RebootSafeFreeze.tracked()
                val enabled = HailData.rebootSafeFreezing
                packages.distinct().groupBy { pkg -> RebootSafeFreeze.route(pkg, frozen, enabled, tracked) }
            }
            val results = mutableListOf<FreezeResult>()
            for ((route, group) in routes) {
                currentCoroutineContext().ensureActive()
                val actualMode = if (route == RebootSafePolicy.Route.SUSPEND) HailData.MODE_SHIZUKU_SUSPEND else mode
                trace?.event("freeze_route", null, "requestedMode" to mode, "effectiveBackend" to actualMode,
                    "reason" to when (route) {
                        RebootSafePolicy.Route.SUSPEND -> "reboot_safe_recovery"
                        RebootSafePolicy.Route.ORIGINAL -> "retain_original_package_state"
                        RebootSafePolicy.Route.REFUSE -> "offline_recovery_unsupported"
                    }, "packages" to group.size)
                if (route == RebootSafePolicy.Route.REFUSE) {
                    val reason = app.getString(R.string.reboot_safe_not_supported)
                    results += FreezeResult(emptySet(), emptySet(), emptySet(), group.toSet(),
                        failureMessage = reason, failureReasons = group.associateWith { reason })
                    continue
                }
                val fallbackCandidates = linkedSetOf<String>()
                var result = changeFrozenWithMode(group, frozen, includeLabel, actualMode, source, trace,
                    admissionCheck, installedTargetsOnly, refreshAdmission, beforeApply,
                    rebootSafeRequest = route == RebootSafePolicy.Route.SUSPEND,
                    suspensionFallbackCandidates = fallbackCandidates, undoEntries = undoEntries)
                result = FreezeCompatibilityRecovery.recover(result, fallbackCandidates,
                    mode == HailData.MODE_SHIZUKU_DISABLE, frozen, route == RebootSafePolicy.Route.SUSPEND,
                    privacyJournal) { retry ->
                        trace?.event("freeze_fallback_started", null, "requestedMode" to mode,
                            "effectiveBackend" to mode, "packages" to retry.size,
                            "reason" to "Verified suspension refusal; retry the original disable request")
                        val recovery = changeFrozenWithMode(retry, frozen, includeLabel, mode, source, trace,
                            admissionCheck, true, refreshAdmission, beforeApply, rebootSafeDisableFallback = true, undoEntries = undoEntries)
                        trace?.event("freeze_fallback_complete", null, "verified" to recovery.recoveryFallbacks.size,
                            "failed" to recovery.failed.size, "offlineRecovery" to "REQUIRES_SHIZUKU")
                        recovery
                }
                results += result
            }
            return complete(RebootSafeFreeze.combine(results))
        } catch (error: CancellationException) {
            if (trace?.action == "freeze" || trace?.action == "unfreeze") trace.complete("CANCELLED_UNKNOWN",
                "reconciliationRequired" to true, "rollbackVerified" to false)
            throw error
        } catch (error: Exception) {
            if (trace?.action == "freeze" || trace?.action == "unfreeze") trace.complete("FAILED",
                "errorType" to error.javaClass.simpleName)
            throw error
        }
    }

    private suspend fun changeFrozenWithMode(packages: Collection<String>, frozen: Boolean, includeLabel: Boolean,
                              mode: String, source: String, trace: DecisionTrace?,
                              admissionCheck: (() -> Boolean)?, installedOnly: Boolean,
                              refreshAdmission: (suspend () -> Boolean)?,
                              beforeApply: ((batch: Set<String>, newlyChanged: Set<String>) -> Unit)?,
                              rebootSafeRequest: Boolean = false,
                              suspensionFallbackCandidates: MutableSet<String>? = null,
                              rebootSafeDisableFallback: Boolean = false,
                              undoEntries: MutableMap<String, FreezeUndoState.Entry>? = null): FreezeResult {
        trace?.event("queued", null, "packages" to packages.size, "freeze" to frozen)
        if (packages.isEmpty()) {
            trace?.skipped(null, "No target packages")
            return FreezeResult(emptySet(), emptySet(), emptySet(), emptySet())
        }
        val touched = linkedSetOf<String>()
        val refreshPackages = linkedSetOf<String>()
        var labelInfo: ApplicationInfo? = null
        val trackerPause = com.aistra.hail.firewall.trackers.TrackerRepository.pauseAutomaticAdmission()
        val queuedAt = android.os.SystemClock.elapsedRealtime()
        return try {
            val result = mutations.withLock(PriorityMutationGate.priority(source, frozen, packages.size), packages.toSet()) {
                trace?.event("mutation_started", null, "packages" to packages.size,
                    "lockWaitMs" to (android.os.SystemClock.elapsedRealtime() - queuedAt).coerceAtLeast(0))
                withContext(Dispatchers.IO) {
                    if (refreshAdmission?.invoke() == false || admissionCheck?.invoke() == false) {
                        trace?.skipped(null, "Automatic freeze trigger expired while queued")
                        return@withContext FreezeResult(emptySet(), emptySet(), emptySet(), emptySet())
                    }
                    com.aistra.hail.privacy.PrivacyRuntime.onFreezeRequest(app, packages.toSet(), source)
                    val mutationJob = currentCoroutineContext().job
                    val infoByPackage = mutableMapOf<String, ApplicationInfo>()
                    val undoIdentities = mutableMapOf<String, FreezeUndoState.Identity>()
                    val lookup = PackageLookup(mode, trace) { !mutationJob.isActive }
                    val targetSetting = if (frozen) lookup.disableSetting else PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    trace?.event("backend_selected", null, "backend" to mode,
                        "requestedSetting" to targetSetting.takeIf { mode.endsWith(HailData.DISABLE) }, "reason" to when {
                            !mode.endsWith(HailData.DISABLE) -> "Use the selected working mode"
                            !frozen -> "Explicitly enable for the current Android user"
                            targetSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "ADB-backed Shizuku uses disable-user"
                            targetSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "Privileged backend uses full disable"
                            else -> "Disable backend is unavailable"
                        })
                    val failureReasons = mutableMapOf<String, String>()
                    val singleWrites = mutableSetOf<String>()
                    val retainedSettings = mutableSetOf<String>()
                    val previouslyFrozen = mutableSetOf<String>()
                    val preservedSuspensions = mutableSetOf<String>()
                    val fallbackBlocked = mutableSetOf<String>()
                    val fallbackAttempted = mutableSetOf<String>()
                    val fallbackIdentities = mutableMapOf<String, Int>()
                    val fallbackCapabilities = if (rebootSafeDisableFallback)
                        packages.chunked(64).flatMap { HShizuku.suspensionCapabilities(it, trace).entries }
                            .associate { it.key to it.value }
                    else emptyMap()
                    val shellDisable = mode == HailData.MODE_SHIZUKU_DISABLE &&
                        lookup.disableSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    fun recordFailure(pkg: String, error: Exception) {
                        if (error is CancellationException) throw error
                        trace?.error("android_error", pkg, error)
                        HLog.e(error)
                        val cause = (error as? InvocationTargetException)?.targetException ?: error
                        failureReasons[pkg] = (cause.message?.lineSequence()?.firstOrNull() ?: cause.javaClass.simpleName).take(350)
                        if (rebootSafeRequest && cause is SuspensionFailure && cause.mayUseRequestedDisable)
                            suspensionFallbackCandidates?.add(pkg)
                        if (frozen && shellDisable) automaticFreezeRestrictions.record(pkg, mode,
                            cause, android.os.SystemClock.elapsedRealtime())
                    }
                    val scanned = FreezeBatch.run(packages, BuildConfig.APPLICATION_ID, frozen,
                        state = packageState@{ pkg ->
                            mutationJob.ensureActive()
                            val record = if (packages.size >= 8)
                                lookup.fromInventory(pkg, forChange = true, installedOnly = installedOnly) else lookup.find(pkg)
                            // Bulk controls apply to installed apps. An explicit per-app control
                            // may still change a retained system setting.
                            if (installedOnly && record != null && !record.installed) {
                                trace?.event("package_state", pkg, "installed" to false,
                                    "retainedMetadata" to true, "installedOnlySkip" to true)
                                return@packageState AppInfo.State.NOT_INSTALLED
                            }
                            if (rebootSafeDisableFallback && record?.installed == true) {
                                val fresh = runCatching { lookup.shizuku?.application(pkg) }
                                    .onFailure { trace?.error("fallback_readback_failed", pkg, it) }.getOrNull()
                                val blocked = when {
                                    fresh == null -> "Fresh installed-package state is unavailable"
                                    !PackageReadbackIdentity.matches(pkg, fresh.packageName, fresh.uid, HPackages.myUserId) ||
                                        fresh.uid != record.info?.uid -> "Package identity changed before freeze fallback"
                                    RebootSafeFreeze.isEssential(pkg) -> "Essential apps cannot use a freeze fallback"
                                    fallbackCapabilities[pkg] != SuspensionCapability.ALLOWED ->
                                        "Android suspension policy did not authorize a compatibility fallback"
                                    else -> null
                                }
                                if (blocked != null) {
                                    fallbackBlocked += pkg
                                    recordFailure(pkg, IllegalStateException(blocked))
                                    return@packageState AppInfo.State.UNFROZEN
                                }
                                if (fresh != null && fresh.flags and ApplicationInfo.FLAG_SUSPENDED != 0) {
                                    // A concurrently completed suspension already meets the original request.
                                    preservedSuspensions += pkg
                                    return@packageState AppInfo.State.FROZEN
                                }
                                if (fresh != null) fallbackIdentities[pkg] = fresh.uid
                            }
                            if (shellDisable &&
                                (record?.enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED ||
                                    record?.enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED)) singleWrites.add(pkg)
                            if (includeLabel) record?.info?.let { infoByPackage[pkg] = it }
                            state(record, mode, targetSetting, trace, pkg).also { current ->
                                if (undoEntries != null && frozen && record?.installed == true &&
                                    current == AppInfo.State.UNFROZEN && record.info != null && !isAppFrozen(record.info, mode)) {
                                    undoIdentity(pkg)?.let { undoIdentities[pkg] = it }
                                }
                                // A request can repair an already frozen package (e.g. upgrade
                                // disable-user or restore its stopped flag). Keep those writes in
                                // changed for bookkeeping, but do not count them as newly frozen.
                                // The display-state check uses the same record, not another lookup.
                                if (frozen && record?.installed == true &&
                                    (current == AppInfo.State.FROZEN ||
                                        (mode.endsWith(HailData.DISABLE) && state(record, mode) == AppInfo.State.FROZEN))) {
                                    previouslyFrozen.add(pkg)
                                }
                                if (record?.installed == false && !current.unavailable) {
                                    retainedSettings.add(pkg)
                                    // Restore upstream's individual call for retained system entries.
                                    singleWrites.add(pkg)
                                }
                            }
                        },
                        trace = trace,
                        adaptive = true,
                        apply = batch@{ batch ->
                            mutationJob.ensureActive()
                            if (admissionCheck?.invoke() == false) {
                                trace?.skipped(null, "Automatic freeze trigger expired before batch write")
                                return@batch emptySet()
                            }
                            // Journal under the mutation gate before Android changes; existing
                            // freezes never become this operation's property to undo later.
                            if (beforeApply != null) {
                                val writing = batch.toSet()
                                beforeApply(writing, if (frozen) writing - previouslyFrozen else writing)
                            }
                            touched += batch
                            val succeeded = when (mode) {
                                HailData.MODE_SU_DISABLE, HailData.MODE_SU_HIDE,
                                HailData.MODE_SU_SUSPEND, HailData.MODE_SU_STOP ->
                                    HShell.setAppsFrozen(batch, frozen, mode, trace, ::recordFailure) { !mutationJob.isActive }
                                HailData.MODE_SHIZUKU_DISABLE -> {
                                    val service = lookup.shizuku
                                    if (service == null) {
                                        trace?.skipped(null, "Authorized Shizuku package service unavailable")
                                        emptySet()
                                    } else {
                                        val permitted = if (rebootSafeDisableFallback) {
                                            // Revalidate policy and identity immediately before each bounded write.
                                            val policies = HShizuku.suspensionCapabilities(batch, trace)
                                            batch.filter { pkg ->
                                                if (pkg in fallbackBlocked) false else {
                                                    val fresh = runCatching { service.application(pkg) }.getOrNull()
                                                    val valid = fresh != null && fresh.enabled &&
                                                        PackageReadbackIdentity.matches(pkg, fresh.packageName, fresh.uid, HPackages.myUserId) &&
                                                        fresh.flags and ApplicationInfo.FLAG_SUSPENDED == 0 &&
                                                        fresh.uid == fallbackIdentities[pkg] &&
                                                        policies[pkg] == SuspensionCapability.ALLOWED && !RebootSafeFreeze.isEssential(pkg)
                                                    if (!valid) recordFailure(pkg, IllegalStateException(
                                                        "Package state, identity or policy changed before freeze fallback"))
                                                    valid
                                                }
                                            }
                                        } else batch
                                        if (rebootSafeDisableFallback && !RebootSafeFreeze.beginDisableFallback(permitted.toSet())) {
                                            permitted.forEach { recordFailure(it, IllegalStateException("Could not persist freeze recovery provenance")) }
                                            emptySet()
                                        } else {
                                            if (rebootSafeDisableFallback) fallbackAttempted += permitted
                                            service.setDisabled(permitted, frozen, singleWrites, trace, ::recordFailure)
                                        }
                                    }
                                }
                                HailData.MODE_SHIZUKU_SUSPEND -> {
                                    // Persist the recovery route before writing the Android state.
                                    val recoverable = if (frozen && (rebootSafeRequest || HailData.rebootSafeFreezing) && HTarget.Q)
                                        batch.filter(HailData::isChecked).toSet() else emptySet()
                                    if (!RebootSafeFreeze.remember(recoverable)) {
                                        batch.forEach { recordFailure(it, IllegalStateException("Could not persist recovery state")) }
                                        emptySet()
                                    } else HShizuku.setAppsSuspended(batch, frozen, trace, ::recordFailure) { mutationJob.ensureActive() }
                                }
                                HailData.MODE_OWNER_SUSPEND -> HPolicy.setSuspended(batch, frozen, trace)
                                HailData.MODE_DHIZUKU_SUSPEND -> HDhizuku.setSuspended(batch, frozen, trace)
                                else -> batch.filterTo(linkedSetOf()) { pkg ->
                                    try {
                                        setAppFrozen(pkg, frozen, mode, trace)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        recordFailure(pkg, e)
                                        false
                                    }
                                }
                            }
                            if (trace != null) for (pkg in batch) {
                                if ((!mode.endsWith(HailData.DISABLE) || pkg !in succeeded) &&
                                        (mode != HailData.MODE_SHIZUKU_DISABLE || lookup.shizuku == null)) {
                                    observeAfterChange(trace, pkg, mode, lookup, pkg in succeeded)
                                }
                            }
                            succeeded
                        })
                    // If screen-off expired, verify only writes already attempted. Do not force-stop
                    // previously unchanged apps after the screen has been turned back on.
                    val applied = if (admissionCheck?.invoke() == false)
                        scanned.copy(unchanged = emptySet()) else scanned
                    val checks = when {
                        frozen && mode.endsWith(HailData.DISABLE) ->
                            lookup.verifyDisabled((applied.changed + applied.unchanged) - preservedSuspensions, retainedSettings)
                        retainedSettings.isNotEmpty() ->
                            lookup.verifyRetainedEnabled(retainedSettings.filterTo(mutableSetOf()) { it in applied.changed || it in applied.unchanged })
                        else -> PackageLookup.Verification()
                    }
                    val unconfirmed = checks.unconfirmed
                    val repaired = applied.unchanged.intersect(checks.repaired)
                    val partialMessage = if (unconfirmed.isEmpty()) null else
                        app.getString(if (frozen) R.string.disable_unconfirmed else R.string.enable_unconfirmed)
                    for (pkg in unconfirmed) failureReasons[pkg] = requireNotNull(partialMessage)
                    val result = if (unconfirmed.isEmpty() && repaired.isEmpty()) applied else applied.copy(
                        changed = applied.changed - unconfirmed + repaired,
                        unchanged = applied.unchanged - unconfirmed - repaired,
                        failed = applied.failed + unconfirmed
                    )
                    if (!frozen && mode == HailData.MODE_SHIZUKU_SUSPEND) {
                        RebootSafeFreeze.forget(result.changed + result.unchanged)
                    }
                    if (mode == HailData.MODE_SHIZUKU_SUSPEND)
                        RebootSafeFreeze.forgetDisabledFallbacks(result.changed + result.unchanged)
                    val verifiedFallbacks = if (rebootSafeDisableFallback)
                        (result.changed + result.unchanged) - retainedSettings - preservedSuspensions else emptySet()
                    if (rebootSafeDisableFallback) {
                        val cleared = (fallbackAttempted - verifiedFallbacks).filterTo(mutableSetOf()) { pkg ->
                            runCatching { lookup.shizuku?.application(pkg) }.getOrNull()?.let {
                                it.packageName == pkg && it.uid == fallbackIdentities[pkg] &&
                                    it.uid >= 0 && it.uid / 100000 == HPackages.myUserId && it.enabled
                            } == true
                        }
                        if (!RebootSafeFreeze.settleDisableFallback(verifiedFallbacks, cleared))
                            trace?.event("recovery_provenance_pending", null, "packages" to verifiedFallbacks.size)
                    } else if (!frozen && mode.endsWith(HailData.DISABLE)) {
                        RebootSafeFreeze.forgetDisabledFallbacks((result.changed + result.unchanged + result.notInstalled) - retainedSettings)
                    } else if (frozen && mode.endsWith(HailData.DISABLE)) {
                        // A prior process may have died after writing disable but before journaling readback.
                        val pending = RebootSafeFreeze.pendingDisabledFallbacks()
                        val verifiedPending = ((result.changed + result.unchanged) - retainedSettings).intersect(pending)
                        RebootSafeFreeze.settleDisableFallback(verifiedPending, result.notInstalled.intersect(pending))
                    }
                    RebootSafeFreeze.forgetDisabledFallbacks(result.notInstalled)
                    trace?.event("package_verification_complete", null, "changed" to result.changed.size,
                        "unchanged" to result.unchanged.size, "failed" to result.failed.size,
                        "retainedSettings" to checks.retained.size)
                    // Only confirmed installed package transitions own a freeze firewall rule.
                    // A failed firewall must not rewrite the independently verified Android result.
                    // Reboot-safe suspension substitutes for Disable, not for its independent
                    // automatic network protection. Preserve the same ownership transition.
                    val firewallFailures = if ((mode.endsWith(HailData.DISABLE) || rebootSafeRequest || source == UNDO_SOURCE) &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val confirmed = (if (frozen) result.changed else result.changed + result.unchanged) - retainedSettings
                        trace?.event("freeze_firewall_started", null, "packages" to confirmed.size)
                        withContext(NonCancellable) {
                            FreezeFirewall.onTransition(app, confirmed, frozen)
                        }.also { failures ->
                            trace?.event("freeze_firewall_complete", null, "failures" to failures.size)
                            failures.forEach { (pkg, detail) -> trace?.event("freeze_firewall_failed", pkg, "detail" to detail) }
                        }
                    } else emptyMap()
                    refreshPackages.addAll(touched)
                    refreshPackages.addAll(repaired)
                    refreshPackages.addAll(unconfirmed)
                    val single = result.changed.singleOrNull() ?: result.unchanged.singleOrNull()
                    labelInfo = single?.let(infoByPackage::get)
                    val failed = result.failed.singleOrNull()
                    val failureMessage = if (failed != null && failed in unconfirmed && result.changed.isEmpty() &&
                        result.unchanged.isEmpty() && result.missing.isEmpty() && result.notInstalled.isEmpty()) partialMessage
                    else if (failed != null && mode.endsWith(HailData.DISABLE) &&
                        result.changed.isEmpty() && result.unchanged.isEmpty() && result.missing.isEmpty() && result.notInstalled.isEmpty()) {
                        val info = infoByPackage[failed] ?: HPackages.getApplicationInfoOrNull(failed)
                        val androidError = failureReasons[failed]
                        listOfNotNull(disableFailureMessage(failed, mode, info, androidError), androidError).joinToString("\n").ifBlank { null }
                    } else null
                    trace?.event("batch_result", null, "changed" to result.changed.size, "unchanged" to result.unchanged.size,
                        "missing" to result.missing.size, "notInstalled" to result.notInstalled.size, "failed" to result.failed.size,
                        "retainedSettings" to checks.retained.size, "effectiveBackend" to mode,
                        "recoveryFallbacks" to verifiedFallbacks.size)
                    if (undoEntries != null) {
                        for (pkg in result.changed - previouslyFrozen - checks.retained) {
                            undoIdentities[pkg]?.let { identity ->
                                undoEntries[pkg] = FreezeUndoState.Entry(pkg, mode, identity)
                            }
                        }
                    }
                    result.copy(failureMessage = failureMessage, failureReasons = failureReasons,
                        retainedSettings = checks.retained, firewallFailures = firewallFailures,
                        previouslyFrozen = previouslyFrozen.toSet(), recoveryFallbacks = verifiedFallbacks)
                }
            }
            // Resource loading is presentation work, not part of the serialized Android mutation.
            val info = labelInfo
            trace?.event("mutation_released")
            if (info != null) result.copy(singleLabel = AppMetadataRepository.cachedLabel(info)
                ?: withContext(Dispatchers.IO) {
                    runCatching { info.loadLabel(app.packageManager).toString() }.getOrNull()
                }) else result
        } catch (e: CancellationException) {
            trace?.event("cancelled")
            throw e
        } catch (e: Exception) {
            trace?.error("operation_failed", null, e)
            throw e
        } finally {
            trackerPause.close()
            // Cancellation or an uncertain backend response can still leave Android changed.
            refreshPackages.addAll(touched)
            if (refreshPackages.isNotEmpty()) {
                AppMetadataRepository.invalidate(refreshPackages)
                changed.tryEmit(Unit)
                app.setAutoFreezeService()
            }
            trace?.event("backend_returned", null, "effectiveBackend" to mode)
        }
    }

    /** A user-mediated Android recovery is verified under the same package mutation gate.
     * Retain a suspension marker when its automatic firewall journal still needs reconciliation. */
    internal suspend fun confirmNativeRecovery(pkg: String): Boolean =
        mutations.withLock(PriorityMutationGate.Priority.LAUNCH, setOf(pkg)) {
            withContext(Dispatchers.IO) {
                val info = HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER)
                if (info == null || !info.enabled || HPackages.isHidden(info) ||
                    info.flags and ApplicationInfo.FLAG_SUSPENDED != 0) return@withContext false
                RebootSafeFreeze.forgetDisabledFallbacks(setOf(pkg))
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || pkg !in FreezeFirewall.tracked(app))
                    RebootSafeFreeze.forget(setOf(pkg))
                true
            }
        }

    /** Resolve a write-ahead fallback journal with fresh state before presenting its recovery method. */
    private fun reconcileRecoveryMethods(packages: Set<String>?, trace: DecisionTrace?) {
        val recorded = RebootSafeFreeze.disabledFallbacks() + RebootSafeFreeze.pendingDisabledFallbacks()
        val targets = if (packages == null) recorded else recorded.intersect(packages)
        if (targets.isEmpty()) return
        val lookup = PackageLookup(HailData.MODE_SHIZUKU_DISABLE, trace)
        val disabled = linkedSetOf<String>()
        val cleared = linkedSetOf<String>()
        val unsuspended = linkedSetOf<String>()
        for (pkg in targets) {
            val record = lookup.find(pkg) ?: continue // Missing evidence does not prove an uninstall.
            val info = record.info
            if (info == null || info.packageName != pkg || info.uid < 0 || info.uid / 100000 != HPackages.myUserId) continue
            when {
                !record.installed -> { cleared += pkg; unsuspended += pkg }
                HTarget.N && info.flags and ApplicationInfo.FLAG_SUSPENDED != 0 -> cleared += pkg
                info.enabled && !HPackages.isHidden(info) -> { cleared += pkg; unsuspended += pkg }
                !info.enabled && record.enabledSetting in setOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) -> disabled += pkg
            }
        }
        val saved = RebootSafeFreeze.settleDisableFallback(disabled, cleared)
        if (saved) RebootSafeFreeze.forget(unsuspended)
        trace?.event("recovery_methods_reconciled", null, "verifiedDisabled" to disabled.size,
            "cleared" to cleared.size, "pending" to (targets - disabled - cleared).size, "persisted" to saved)
    }

    /** Package broadcasts are scoped; resume/reconnect requests still verify every tracked rule. */
    suspend fun reconcileFreezeFirewall(packages: Set<String>? = null,
                                       includePending: Boolean = true): FreezeFirewallReconcileResult? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val request = FreezeReconcileRequests.Request(packages?.toSet())
        val trace = DecisionLog.begin("freeze_firewall", "reconcile")
        trace?.event("queued", null, "full" to (request.packages == null),
            "requestedPackages" to request.packages?.size)
        val queuedAt = android.os.SystemClock.elapsedRealtime()
        return try {
            mutations.withLock {
                trace?.event("mutation_started", null,
                    "lockWaitMs" to (android.os.SystemClock.elapsedRealtime() - queuedAt).coerceAtLeast(0))
                withContext(Dispatchers.IO) {
                    reconcileRecoveryMethods(request.packages, trace)
                    val tracked = FreezeFirewall.tracked(app)
                    // Pending and unverified rules remain retryable even when a different
                    // tracked package triggered this scan. Never acquire an untracked rule.
                    val retry = if (!includePending || request.packages == null || tracked.isEmpty()) emptySet()
                        else FreezeFirewall.retryKeys(app)
                    val candidates = request.targets(tracked, retry)
                    val deferred = FreezeFirewall.deferredUnsupported(app, candidates, request.packages.orEmpty())
                    val targets = candidates - deferred
                    trace?.event("reconcile_scope", null, "tracked" to tracked.size,
                        "packages" to targets.size, "deferredUnsupported" to deferred.size,
                        "retryPackages" to retry.intersect(targets).size.takeIf { request.packages != null })
                    if (targets.isEmpty()) {
                        trace?.event("reconcile_complete", null, "packages" to 0)
                        return@withContext null
                    }
                    val frozen = linkedSetOf<String>()
                    val thawed = linkedSetOf<String>()
                    // Prefer the authoritative current-user enabled setting over cached ApplicationInfo
                    // flags, which may still reflect the previous state when a package broadcast arrives.
                    val privileged = if (HShizuku.isAuthorized()) runCatching { HShizuku.packageService() }.getOrNull() else null
                    val recoveryTracked = RebootSafeFreeze.tracked()
                    targets.forEach { pkg ->
                        currentCoroutineContext().ensureActive()
                        val setting = if (privileged != null) runCatching { privileged.setting(pkg) }.getOrNull()
                            else HPackages.currentEnabledSetting(pkg)
                        // Recoverable suspension does not change the application enabled setting.
                        // Keep the automatic rule while Android still confirms suspension, even
                        // with the toggle off. Unknown readback retains the existing ownership.
                        if (pkg in recoveryTracked &&
                            (setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                                setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)) {
                            val info = if (privileged != null) runCatching { privileged.application(pkg) }.getOrNull()
                                else HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER)
                            if (info == null) return@forEach
                            if (RebootSafeFreeze.isRecoverableSuspension(info)) {
                                frozen.add(pkg)
                                return@forEach
                            }
                            // Native recovery can complete outside Hail. Only confirmed live
                            // unsuspension retires the recovery marker; the firewall's own
                            // durable journal handles cleanup when Shizuku becomes available.
                            if (info.enabled && info.flags and ApplicationInfo.FLAG_SUSPENDED == 0) {
                                RebootSafeFreeze.forget(setOf(pkg))
                                thawed.add(pkg)
                                return@forEach
                            }
                        }
                        when (setting) {
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> frozen.add(pkg)
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> thawed.add(pkg)
                            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> {
                                val info = if (privileged != null) runCatching { privileged.application(pkg) }.getOrNull()
                                    else HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER)
                                if (info?.enabled == true) thawed.add(pkg)
                                else if (info != null) frozen.add(pkg)
                            }
                            // An uncertain package state keeps ownership for recovery; the
                            // network reconciliation below invalidates its cached verification.
                            else -> Unit
                        }
                    }
                    trace?.event("reconcile_readback_complete", null, "frozen" to frozen.size,
                        "thawed" to thawed.size, "unconfirmed" to targets.size - frozen.size - thawed.size)
                    val result = FreezeFirewall.reconcile(app, frozen, thawed, targets - frozen - thawed)
                    FirewallDebugSnapshot.recordAutomatic(app, result, deferred.size)
                    trace?.event("reconcile_complete", null, "packages" to targets.size,
                        "deferredUnsupported" to deferred.size, "totalPending" to FreezeFirewall.retryKeys(app).size,
                        "networkChecked" to result.checked, "networkVerified" to result.verified,
                        "networkPending" to result.pending, "released" to result.released,
                        "failures" to result.errors.size, "categories" to result.categories.joinToString(","))
                    result
                }
            }
        } catch (cancelled: CancellationException) {
            trace?.event("cancelled")
            throw cancelled
        } catch (error: Exception) {
            trace?.error("operation_failed", null, error)
            throw error
        }
    }

    private fun observeAfterChange(trace: DecisionTrace, pkg: String, mode: String, lookup: PackageLookup, accepted: Boolean) {
        // An observation must never change the outcome of the operation it is explaining.
        runCatching {
            if (mode.endsWith(HailData.DISABLE)) {
                val service = lookup.shizuku
                val state = if (service != null) service.setting(pkg) else HPackages.currentEnabledSetting(pkg)
                trace.event("readback", pkg, "reader" to if (service != null) "Shizuku IPackageManager" else "PackageManager",
                    "observedSetting" to state, "backendAccepted" to accepted)
            } else {
                val record = HPackages.findForUser(pkg)
                trace.event("readback", pkg, "reader" to "PackageManager", "installed" to record?.installed,
                    "observedFrozen" to record?.info?.let { isAppFrozen(it, mode) }, "backendAccepted" to accepted)
            }
        }.onFailure { trace.error("readback_failed", pkg, it) }
    }

    private fun disableFailureMessage(pkg: String, mode: String, info: ApplicationInfo?, error: String?): String? {
        if (mode == HailData.MODE_SHIZUKU_DISABLE) {
            if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return app.getString(R.string.start_shizuku)
            if (!runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false))
                return app.getString(R.string.authorize_shizuku)
            if (error?.contains("Shell cannot change component state") == true)
                return app.getString(R.string.package_shell_refused, pkg)
        }
        return if (info != null && HPackages.isSystemApp(info)) app.getString(R.string.system_app_change_failed, pkg) else null
    }

    fun resultMessage(result: FreezeResult, frozen: Boolean): String {
        if (result.retainedSettings.isNotEmpty()) {
            val storedMessage = app.getString(if (frozen) R.string.retained_disable_confirmed else R.string.retained_enable_confirmed,
                result.retainedSettings.size)
            val installedResult = result.copy(changed = result.changed - result.retainedSettings,
                unchanged = result.unchanged - result.retainedSettings, retainedSettings = emptySet(), singleLabel = null)
            return if (installedResult.changed.isEmpty() && installedResult.unchanged.isEmpty() &&
                installedResult.failed.isEmpty() && installedResult.missing.isEmpty() && installedResult.notInstalled.isEmpty()) storedMessage
            else resultMessage(installedResult, frozen) + "\n" + storedMessage
        }
        result.failureMessage?.let { return it }
        if (result.notInstalled.isNotEmpty()) {
            return app.getString(if (frozen) R.string.freeze_counts_inactive else R.string.unfreeze_counts_not_installed,
                result.changed.size, result.unchanged.size, result.notInstalled.size, result.missing.size, result.failed.size)
        }
        if (result.failed.isNotEmpty() || result.missing.isNotEmpty()) {
            if (result.failed.size == 1 && result.missing.isEmpty() && result.changed.isEmpty() && result.unchanged.isEmpty()) {
                return app.getString(if (!frozen && HailData.workingMode.endsWith(HailData.STOP))
                    R.string.stop_unfreeze else R.string.permission_denied)
            }
            return app.getString(R.string.freeze_partial, result.changed.size, result.unchanged.size,
                result.missing.size, result.failed.size)
        }
        if (result.changed.isEmpty() && result.unchanged.isNotEmpty()) {
            val target = result.singleLabel ?: result.unchanged.size.toString()
            return app.getString(if (frozen) R.string.already_frozen else R.string.already_unfrozen, target)
        }
        val display = result.changed.singleOrNull()?.let { result.singleLabel ?: it } ?: result.changed.size.toString()
        return app.getString(if (frozen) R.string.msg_freeze else R.string.msg_unfreeze, display)
    }

    /** Null means no launch screen or a user-mediated Settings recovery was opened. */
    suspend fun prepareLaunch(pkg: String, mode: String = HailData.workingMode,
                              trace: DecisionTrace? = DecisionLog.begin("app_manager", "launch", mode, pkg),
                              onUnfrozen: suspend (Int) -> Unit = {},
                              onUnfreezeResult: (FreezeResult) -> Unit = {},
                              onRecoveryRequested: () -> Unit = {},
                              beforeUnfreeze: suspend () -> Unit = {}): Intent? {
        val trackerPause = com.aistra.hail.firewall.trackers.TrackerRepository.pauseAutomaticAdmission()
        try {
            val hasLauncher = withContext(Dispatchers.IO) {
                val record = PackageLookup(mode, trace).find(pkg)
                if (record?.installed != true) throw PackageManager.NameNotFoundException(app.getString(R.string.app_not_installed))
                HPackages.hasLauncherActivity(pkg, trace)
            }
            // A background system component is still installed and can be managed. A simple launch
            // tap has nothing to open, so it must not thaw the component or an associated tag.
            if (hasLauncher == false) {
                trace?.skipped(pkg, "Installed package has no launcher activity; no launch changes requested")
                return null
            }
            com.aistra.hail.privacy.ProtectedLaunchGuard.verify(pkg)
            if (RebootSafeFreeze.offlineRecoveryAllowed(pkg, mode) &&
                withContext(Dispatchers.IO) { !HShizuku.isAuthorized(trace) }) {
                // Launch the real activity, not the private Android suspension dialog.
                // Android intercepts the launch and presents its own unsuspend action.
                val info = withContext(Dispatchers.IO) {
                    HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER)
                }
                if (info?.enabled == true && !HPackages.isHidden(info)) {
                    val recoveryIntent = withContext(Dispatchers.IO) { RebootSafeFreeze.launchIntent(pkg) }
                    if (recoveryIntent != null) {
                        com.aistra.hail.privacy.ProtectedLaunchGuard.verify(pkg, notifyFailure = true)
                        trace?.event("offline_recovery_launch_requested", pkg)
                        onRecoveryRequested()
                        return recoveryIntent
                    }
                } else if (info != null && withContext(Dispatchers.IO) {
                        HPackages.currentEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    }) {
                    // A normal app cannot change another app's enabled setting. Only Settings
                    // can offer user recovery when this firmware permits it.
                    withContext(Dispatchers.Main.immediate) {
                        app.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse(HPackages.packageUri(pkg))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        HUI.showToast(R.string.reboot_safe_enable_hint)
                    }
                    trace?.event("offline_recovery_settings_opened", pkg)
                    return null
                }
                withContext(Dispatchers.Main.immediate) { HUI.showToast(R.string.reboot_safe_unavailable) }
                throw FreezeActionException(app.getString(R.string.reboot_safe_unavailable))
            }
            beforeUnfreeze()
            var thawed = false
            // Launching is the Android operation that clears a force-stop.
            if (mode.endsWith(HailData.STOP)) {
                trace?.event("launch_policy", pkg, "reason" to "Android clears force-stop when the app starts")
                mutations.withLock(PriorityMutationGate.priority("launch", false, 1), setOf(pkg)) {
                    withContext(Dispatchers.IO) {
                        com.aistra.hail.privacy.PrivacyRuntime.onFreezeRequest(app, setOf(pkg), "launch")
                    }
                }
            } else {
                trace?.event("launch_policy", pkg, "reason" to "Unfreeze before looking for a launcher activity")
                val result = try {
                    changeFrozen(listOf(pkg), false, includeLabel = false, mode = mode, source = "launch", trace = trace)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw FreezeActionException(e.message ?: app.getString(R.string.permission_denied), e)
                }
                onUnfreezeResult(result)
                if (pkg in result.missing || pkg in result.notInstalled || pkg in result.retainedSettings)
                    throw PackageManager.NameNotFoundException(app.getString(R.string.app_not_installed))
                if (pkg in result.failed) throw FreezeActionException(resultMessage(result, false))
                thawed = pkg in result.changed
                if (thawed) onUnfrozen(1)
            }
            val launchIntent = withContext(Dispatchers.IO) {
                var intent = app.packageManager.getLaunchIntentForPackage(pkg)
                trace?.event("launcher_lookup", pkg, "found" to (intent != null))
                if (intent == null && (thawed || mode == HailData.MODE_ISLAND_HIDE)) {
                    for (waitMs in listOf(20L, 40L, 70L, 120L, 250L)) {
                        LauncherChangeSignals.await(pkg, waitMs)
                        intent = app.packageManager.getLaunchIntentForPackage(pkg)
                        trace?.event("launcher_retry", pkg, "delayMs" to waitMs, "found" to (intent != null))
                        if (intent != null) break
                    }
                }
                trace?.event("launch_ready", pkg, "launcherAvailable" to (intent != null))
                intent ?: throw ActivityNotFoundException(app.getString(R.string.activity_not_found))
            }
            com.aistra.hail.privacy.ProtectedLaunchGuard.verify(pkg, notifyFailure = true)
            return launchIntent
        } finally {
            trackerPause.close()
        }
    }

    private fun setAppFrozen(packageName: String, frozen: Boolean, mode: String, trace: DecisionTrace?): Boolean {
        if (trace != null && !mode.endsWith(HailData.DISABLE)) {
            trace.event("backend_request", packageName, "backend" to mode, "freeze" to frozen)
            if (mode.startsWith(HailData.SHIZUKU)) HShizuku.isAuthorized(trace)
        }
        if (!frozen && mode.endsWith(HailData.STOP)) {
            trace?.skipped(packageName, "Android clears force-stop on launch")
            return false
        }
        return when (mode) {
            HailData.MODE_OWNER_HIDE -> HPolicy.setAppHidden(packageName, frozen, trace)
            HailData.MODE_DHIZUKU_HIDE -> HDhizuku.setAppHidden(packageName, frozen, trace)
            HailData.MODE_SU_STOP -> HShell.forceStopApp(packageName, trace)
            HailData.MODE_SU_DISABLE -> HShell.setAppDisabled(packageName, frozen, trace)
            HailData.MODE_SU_HIDE -> HShell.setAppHidden(packageName, frozen, trace)
            HailData.MODE_SU_SUSPEND -> HShell.setAppSuspended(packageName, frozen, trace)
            HailData.MODE_SHIZUKU_STOP -> HShizuku.forceStopApp(packageName, trace)
            HailData.MODE_SHIZUKU_HIDE -> HShizuku.setAppHidden(packageName, frozen, trace)
            HailData.MODE_SHIZUKU_SUSPEND -> HShizuku.setAppSuspended(packageName, frozen, trace)
            HailData.MODE_ISLAND_HIDE -> HIsland.setAppHidden(packageName, frozen, trace)
            HailData.MODE_ISLAND_SUSPEND -> HIsland.setAppSuspended(packageName, frozen, trace)
            HailData.MODE_PRIVAPP_STOP -> HPackages.forceStopApp(packageName, trace)
            HailData.MODE_JAILBREAK_DISABLE, HailData.MODE_PRIVAPP_DISABLE ->
                HPackages.setAppDisabled(packageName, frozen, trace)

            else -> {
                trace?.skipped(packageName, "Selected mode has no package mutation backend")
                false
            }
        }
    }

    suspend fun uninstallApp(packageName: String): Boolean {
        val mode = HailData.workingMode
        val removed = withContext(Dispatchers.IO) {
            when {
                mode.startsWith(HailData.OWNER) -> HPolicy.uninstallApp(packageName)
                mode.startsWith(HailData.DHIZUKU) -> HDhizuku.uninstallApp(packageName)
                mode.startsWith(HailData.SU) || mode.startsWith(HailData.JAILBREAK) -> HShell.uninstallApp(packageName)
                mode.startsWith(HailData.SHIZUKU) -> HShizuku.uninstallApp(packageName)
                else -> false
            }
        }
        if (removed) return true
        withContext(Dispatchers.Main.immediate) {
            HUI.startActivity(Intent.ACTION_DELETE, HPackages.packageUri(packageName))
        }
        return false
    }

    suspend fun reinstallApp(packageName: String): Boolean = withContext(Dispatchers.IO) {
        with(HailData.workingMode) {
            when {
                startsWith(HailData.SU) || startsWith(HailData.JAILBREAK) -> HShell.reinstallApp(packageName)
                startsWith(HailData.SHIZUKU) -> HShizuku.reinstallApp(packageName)
                else -> false
            }
        }
    }

}
