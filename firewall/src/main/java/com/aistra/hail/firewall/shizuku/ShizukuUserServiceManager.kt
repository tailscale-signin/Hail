package com.aistra.hail.firewall.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.FirewallJournal
import com.aistra.hail.firewall.firewall.FirewallJournalStore
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.utils.FirewallControlRequests
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.BuildConfig
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.FirewallObservationFence
import com.aistra.hail.firewall.firewall.BoundedDiagnosticProbe
import com.aistra.hail.firewall.firewall.DiagnosticSample
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import org.json.JSONArray
import org.json.JSONObject

object ShizukuUserServiceManager {
    private const val TAG = "ShizukuUserService"
    private const val BIND_TIMEOUT_MS = 10_000L
    private const val HEALTH_TIMEOUT_MS = 1_500L
    private const val HEALTH_FRESH_MS = 1_000L

    private val lock = Mutex()

    @Volatile
    private var service: IShizuWallUserService? = null
    @Volatile private var serviceVersion: Int? = null
    @Volatile private var migrationBlockers: Set<String> = emptySet()
    @Volatile private var observedServerApi: Int? = null
    @Volatile private var observedServerUid: Int? = null
    @Volatile private var unavailableApiGeneration: Long? = null
    private val functionalHealth = FunctionalHelperHealth()
    private val healthProbe = BoundedDiagnosticProbe<Unit>(
        CoroutineScope(SupervisorJob() + Dispatchers.IO), HEALTH_TIMEOUT_MS)
    // An interrupted caller may leave cleanup running, but never a second cleanup
    // or a new helper write admitted ahead of it.
    private val retirementProbe = BoundedDiagnosticProbe<Boolean>(
        CoroutineScope(SupervisorJob() + Dispatchers.IO), HEALTH_TIMEOUT_MS)

    internal data class CachedStatus(val expectedVersion: Int, val observedVersion: Int?,
        val available: Boolean, val blockers: Set<String>)

    /** Read-only diagnostics; never binds, stops or restarts a helper. */
    internal fun cachedStatus(): CachedStatus = CachedStatus(HelperMigrationPolicy.CURRENT_VERSION,
        serviceVersion, _availability.value, migrationBlockers)

    /** Package metadata and cached connection evidence only; exporting never binds or probes. */
    fun diagnosticSnapshot(context: Context, now: Long = SystemClock.elapsedRealtime()): JSONObject {
        val manager = installedManagerIdentity(context)
        val helper = cachedStatus()
        val functional = functionalHealth.snapshot()
        return JSONObject().apply {
            put("source", "CACHED_BINDING")
            put("managerPackage", manager?.packageName ?: JSONObject.NULL)
            put("managerVersionName", manager?.versionName ?: JSONObject.NULL)
            put("managerVersionCode", manager?.let {
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it)
            } ?: JSONObject.NULL)
            put("managerVersionSource", if (manager != null) "INSTALLED_PACKAGE_METADATA" else "UNAVAILABLE")
            put("serviceApi", observedServerApi ?: JSONObject.NULL)
            put("serverUid", observedServerUid ?: JSONObject.NULL)
            put("expectedProtocol", helper.expectedVersion)
            put("observedProtocol", helper.observedVersion ?: JSONObject.NULL)
            put("available", helper.available)
            put("migrationBlockers", JSONArray(helper.blockers.sorted()))
            put("connectionGeneration", generation.get())
            put("helperPublication", synchronized(this@ShizukuUserServiceManager) { bindingPublication })
            put("functionalHealth", JSONObject().apply {
                put("status", functional.status.name)
                put("scope", "HELPER_TRANSACTION_ONLY")
                put("ageMs", functional.sampledAt.takeIf { it in 0L..now }?.let { now - it } ?: JSONObject.NULL)
                put("durationMs", functional.durationMs)
                put("timeoutMs", HEALTH_TIMEOUT_MS)
                put("fresh", functional.epoch?.let { functionalHealth.recentlyResponsive(it, now, HEALTH_FRESH_MS) } == true)
                put("networkProtectionVerified", false)
            })
        }
    }

    @Suppress("DEPRECATION")
    private fun installedManagerIdentity(context: Context): android.content.pm.PackageInfo? {
        val managerPackages = linkedSetOf("moe.shizuku.privileged.api", "moe.shizuku.manager")
        runCatching { context.packageManager.getPermissionInfo("moe.shizuku.manager.permission.API_V23", 0).packageName }
            .getOrNull()?.let { if (it != context.packageName) managerPackages.add(it) }
        return managerPackages.firstNotNullOfOrNull { packageName ->
            runCatching { context.packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        }
    }

    @Volatile
    private var everExposed = false

    private val generation = AtomicLong()
    private var bindingPublication = 0L

    /** Identity of the published helper, without binding, IPC or changing policy. */
    @Synchronized internal fun bindingEpoch(helper: IShizuWallUserService? = null): FirewallObservationFence.Epoch? {
        val current = service ?: return null
        if (!_availability.value || serviceVersion == null || (helper != null && current.asBinder() != helper.asBinder())) return null
        return FirewallObservationFence.Epoch(generation.get(), bindingPublication)
    }
    private val previousServices = CopyOnWriteArrayList<IShizuWallUserService>()
    private val _availability = MutableStateFlow(false)
    val availability: StateFlow<Boolean> = _availability

    init {
        // Non-sticky: the initial registration must not invalidate an ongoing bind.
        Shizuku.addBinderReceivedListener { invalidate() }
        Shizuku.addBinderDeadListener { invalidate() }
    }

    @Synchronized
    private fun invalidate() {
        service?.let { previousServices.addIfAbsent(it) }
        service = null
        serviceVersion = null
        observedServerApi = null
        observedServerUid = null
        unavailableApiGeneration = null
        functionalHealth.invalidate()
        migrationBlockers = emptySet()
        _availability.value = false
        ForegroundTaskWatcher.invalidateShizuku()
        generation.incrementAndGet()
    }

    private fun args(version: Int) = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, ShizuWallUserService::class.java.name)
    ).daemon(true).processNameSuffix("uidfw").debuggable(BuildConfig.DEBUG).version(version)

    private data class Bound(
        val helper: IShizuWallUserService,
        val version: Int,
        val args: Shizuku.UserServiceArgs,
        val connection: ServiceConnection
    )

    suspend fun obtain(context: Context? = null): IShizuWallUserService? = try {
        obtainForFirewall(context)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** The old service is probed without creating or replacing it. */
    internal suspend fun obtainForFirewall(context: Context? = null): IShizuWallUserService = lock.withLock {
        if (!authorized()) {
            _availability.value = false
            error("Shizuku binder or permission is unavailable")
        }
        val expected = generation.get()
        try {
            check(unavailableApiGeneration != expected) {
                "Privileged API is unavailable for this binding [UID_CAPABILITY_UNAVAILABLE] [SHIZUKU_API_LINKAGE]"
            }
            observedServerApi = Shizuku.getVersion()
            observedServerUid = Shizuku.getUid()
            val cached = alive()
            if (cached != null) {
                check(retirePreviousLeases(cached)) { "Previous helper foreground restoration is pending; new writes are paused" }
                val current = publish(cached, expected)
                requireResponsive(current, expected)
                return@withLock current
            }

            // Version replacement in bindUserService can destroy the old service.
            // Before API 12 there is no non-creating probe; refuse rather than guess.
            check(Shizuku.getVersion() >= 12) { "Shizuku 12 or newer is required for safe helper discovery [SHIZUKU_SERVER_TOO_OLD]" }
            val observed = connect(expected, peekOnly = true)
            check(retirePreviousLeases(observed?.helper)) {
                "Previous helper foreground restoration is pending; new writes are paused"
            }
            val pendingRecovery = observed != null && recoveryPending(context)
            val proof = if (observed != null && pendingRecovery && !everExposed &&
                observed.version in setOf(4710, 4711, 4712)) settledHandoffProof(context) else null
            val settledHandoff = observed != null && HelperMigrationPolicy.mayHandoffSettled(observed.version,
                everExposed, proof?.evidence)
            val selected = if (observed == null) {
                checkGeneration(expected)
                checkNotNull(connect(expected, peekOnly = false))
            } else if (HelperMigrationPolicy.mayReplace(observed.version, pendingRecovery, everExposed) || settledHandoff) {
                // No helper has yet been exposed to callers in this app process.
                // Confirm old foreground leases and watcher shutdown, then recheck
                // durable state before requesting a version change.
                check(boundedRetirement {
                    observed.helper.finishForegroundLeases() == "OK" &&
                        runCatching { observed.helper.stopForegroundWatch() }.isSuccess
                }) {
                    "Legacy Shizuku helper restoration is pending [SHIZUKU_MIGRATION_RECOVERY]"
                }
                checkGeneration(expected)
                val stillSafe = if (settledHandoff) proof != null && settledHandoffProof(context) == proof
                    else !recoveryPending(context)
                if (!stillSafe) {
                    migrationBlockers = setOf("OWNERSHIP_CHANGED_DURING_HANDOFF")
                    Log.w(TAG, "Legacy Shizuku helper retained for recovery [SHIZUKU_MIGRATION_DEFERRED]")
                    observed
                } else {
                    // false detaches the callback; it does not kill the remote helper.
                    Shizuku.unbindUserService(observed.args, observed.connection, false)
                    checkGeneration(expected)
                    checkNotNull(connect(expected, peekOnly = false))
                }
            } else {
                if (observed.version != HelperMigrationPolicy.CURRENT_VERSION) {
                    val blockers = HelperMigrationPolicy.replacementBlockers(observed.version, pendingRecovery, everExposed)
                    migrationBlockers = blockers
                    Log.w(TAG, "Existing Shizuku helper ${observed.version} retained; expected ${HelperMigrationPolicy.CURRENT_VERSION}; " +
                        "blockers=${blockers.joinToString(",")} [SHIZUKU_MIGRATION_DEFERRED]")
                }
                observed
            }
            val current = publish(selected.helper, expected, selected.version)
            requireResponsive(current, expected)
            current
        } catch (cancelled: CancellationException) {
            _availability.value = false
            throw cancelled
        } catch (failure: Exception) {
            _availability.value = false
            if (PrivilegedApiCompatibility.unavailable(failure)) {
                if (generation.get() == expected) unavailableApiGeneration = expected
                throw PrivilegedApiCompatibility.exception(failure)
            }
            throw failure
        } catch (failure: LinkageError) {
            _availability.value = false
            if (generation.get() == expected) unavailableApiGeneration = expected
            throw PrivilegedApiCompatibility.exception(failure)
        }
    }

    // Static kernel UID rules and their baseline/ownership records live outside
    // the helper process. Require an unchanged, readable, current-boot journal
    // with no outstanding writes or leases before allowing its cold handoff.
    private data class HandoffProof(val journal: FirewallJournalStore.State,
        val evidence: HelperMigrationPolicy.SettledEvidence, val requested: Set<String>,
        val verified: Set<String>, val pendingBlocks: Set<String>, val owners: Set<String>,
        val active: Set<String>, val manualEnabled: Boolean)

    private fun settledHandoffProof(context: Context?): HandoffProof? {
        if (context == null || everExposed || WorkingMode.of(context) != WorkingMode.SHIZUKU) return null
        return runCatching {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val enabled = ManualFirewallState.intent(prefs) && FirewallUtils.loadFirewallEnabled(prefs)
            val owners = FreezeFirewall.owners(prefs)
            val journal = FirewallJournal.peek(context) ?: return null
            val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            val busy = ForegroundTaskWatcher.isActive || ManualFirewallState.hasInFlightMutation(prefs) ||
                ManualFirewallState.pendingAllows(prefs).isNotEmpty() || ManualFirewallState.pendingScopes(prefs).isNotEmpty() ||
                ManualFirewallState.pendingChain(prefs).isNotEmpty() || FirewallControlRequests.pending(prefs) != null ||
                FreezeFirewall.hasPendingReleases(prefs) || PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isNotEmpty() ||
                prefs.getStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty().isNotEmpty() ||
                !prefs.getString(MainActivity.KEY_SMART_FOREGROUND_APP, "").isNullOrBlank() ||
                (!enabled && owners.isEmpty())
            val records = journal.records.values
            HandoffProof(journal, HelperMigrationPolicy.SettledEvidence(journal.boot, boot,
                records.count { it.keys.isNotEmpty() }, records.size,
                records.count { it.pending != null || it.leased }, busy),
                ManualFirewallState.requestedKeys(prefs), ManualFirewallState.verifiedKeys(prefs),
                ManualFirewallState.pendingBlocks(prefs), owners, FirewallUtils.loadActivePackages(prefs), enabled)
        }.getOrNull()
    }

    private fun recoveryPending(context: Context?): Boolean {
        if (context == null) return true
        return runCatching {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            ManualFirewallState.intent(prefs) || FirewallControlRequests.pending(prefs) != null ||
                ManualFirewallState.hasInFlightMutation(prefs) || ManualFirewallState.pendingBlocks(prefs).isNotEmpty() ||
                ManualFirewallState.pendingAllows(prefs).isNotEmpty() || ManualFirewallState.pendingScopes(prefs).isNotEmpty() ||
                ManualFirewallState.pendingChain(prefs).isNotEmpty() || FirewallUtils.loadFirewallEnabled(prefs) ||
                prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false) || FreezeFirewall.tracked(context).isNotEmpty() ||
                PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isNotEmpty() ||
                prefs.getStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty().isNotEmpty() ||
                !prefs.getString(MainActivity.KEY_SMART_FOREGROUND_APP, "").isNullOrBlank() ||
                PerUidFirewall.hasRecoveryState(context) || ForegroundTaskWatcher.isActive
        }.getOrDefault(true)
    }

    private fun checkGeneration(expected: Long) {
        check(generation.get() == expected && authorized()) {
            "Shizuku server changed during helper binding [SHIZUKU_BIND_INVALIDATED]"
        }
    }

    @Synchronized
    private fun publish(helper: IShizuWallUserService, expected: Long, version: Int? = serviceVersion): IShizuWallUserService {
        checkGeneration(expected)
        check(helper.asBinder().pingBinder()) { "Shizuku helper disconnected [SHIZUKU_BIND_INVALIDATED]" }
        if (service?.asBinder() != helper.asBinder() || serviceVersion != version) bindingPublication++
        service = helper
        serviceVersion = version
        if (version == HelperMigrationPolicy.CURRENT_VERSION) migrationBlockers = emptySet()
        everExposed = true
        functionalHealth.select(FunctionalHelperHealth.Epoch(expected, bindingPublication))
        return helper
    }

    /** No heartbeat: one bounded transaction on demand, reused briefly within a batch. */
    private suspend fun requireResponsive(helper: IShizuWallUserService, expected: Long) {
        val epoch = synchronized(this) { FunctionalHelperHealth.Epoch(expected, bindingPublication) }
        val startedAt = SystemClock.elapsedRealtime()
        if (functionalHealth.recentlyResponsive(epoch, startedAt, HEALTH_FRESH_MS)) {
            checkGeneration(expected)
            _availability.value = true
            return
        }
        val status = try {
            when (healthProbe.sample {
                // The metrics endpoint is local to the helper. Legacy helpers get a
                // read-only chain call instead. Neither reply proves network coverage.
                val reply = if (HelperMigrationPolicy.supportsDiagnostics(serviceVersion))
                    helper.firewallVerificationMetrics else helper.firewallChainState
                check(reply != null) { "Empty helper transaction [SHIZUKU_HEALTH_FAILED]" }
            }) {
                is DiagnosticSample.Value -> FunctionalHelperHealth.Status.RESPONSIVE
                DiagnosticSample.TimedOut -> FunctionalHelperHealth.Status.TIMED_OUT
                DiagnosticSample.Busy -> FunctionalHelperHealth.Status.BUSY
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (failure: Throwable) {
            if (failure !is Exception && failure !is LinkageError) throw failure
            val now = SystemClock.elapsedRealtime()
            val state = if (PrivilegedApiCompatibility.unavailable(failure))
                FunctionalHelperHealth.Status.CAPABILITY_UNAVAILABLE else FunctionalHelperHealth.Status.FAILED
            functionalHealth.record(epoch, state, now, now - startedAt)
            throw if (PrivilegedApiCompatibility.unavailable(failure)) PrivilegedApiCompatibility.exception(failure)
                else IllegalStateException("Helper transaction failed [SHIZUKU_HEALTH_FAILED]", failure)
        }
        checkGeneration(expected)
        val now = SystemClock.elapsedRealtime()
        check(functionalHealth.record(epoch, status, now, now - startedAt)) {
            "Helper changed during functional observation [SHIZUKU_BIND_INVALIDATED]"
        }
        check(status == FunctionalHelperHealth.Status.RESPONSIVE) {
            if (status == FunctionalHelperHealth.Status.TIMED_OUT)
                "Helper transaction timed out [SHIZUKU_HEALTH_TIMEOUT]"
            else "A previous helper transaction is still pending [SHIZUKU_HEALTH_BUSY]"
        }
        _availability.value = true
    }

    /** A replacement Shizuku server must not strand a still-live older helper lease. */
    private suspend fun boundedRetirement(work: () -> Boolean): Boolean = when (
        val result = retirementProbe.sample { work() }
    ) {
        is DiagnosticSample.Value -> result.value
        DiagnosticSample.Busy, DiagnosticSample.TimedOut -> false
    }

    private suspend fun retirePreviousLeases(current: IShizuWallUserService?): Boolean = boundedRetirement {
        for (previous in previousServices.toList()) {
            val binder = previous.asBinder()
            if (binder == current?.asBinder() || !binder.isBinderAlive) {
                previousServices.remove(previous)
                continue
            }
            val retired = try {
                if (!binder.pingBinder() || previous.finishForegroundLeases() != "OK") false
                else {
                    previous.stopForegroundWatch()
                    true
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            if (retired) {
                previousServices.remove(previous)
            } else {
                Log.w(TAG, "Previous helper foreground restoration is pending; new writes are paused")
                return@boundedRetirement false
            }
        }
        true
    }

    fun peek(): IShizuWallUserService? = alive()

    internal fun supportsUidBatches(helper: IShizuWallUserService): Boolean =
        service?.asBinder() == helper.asBinder() && HelperMigrationPolicy.supportsUidBatches(serviceVersion)

    internal fun supportsDiagnostics(helper: IShizuWallUserService): Boolean =
        service?.asBinder() == helper.asBinder() && HelperMigrationPolicy.supportsDiagnostics(serviceVersion)

    internal fun supportsForegroundObserver(helper: IShizuWallUserService): Boolean =
        service?.asBinder() == helper.asBinder() && HelperMigrationPolicy.supportsForegroundObserver(serviceVersion)

    internal fun protocolVersion(helper: IShizuWallUserService): Int? =
        serviceVersion.takeIf { service?.asBinder() == helper.asBinder() }

    internal fun describeUidReply(helper: IShizuWallUserService, uid: Int, reply: String): String =
        HelperMigrationPolicy.describeUidReply(protocolVersion(helper), uid, reply)

    private fun alive(): IShizuWallUserService? =
        service?.takeIf { authorized() && runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }

    private fun authorized(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private suspend fun connect(expected: Long, peekOnly: Boolean): Bound? {
        checkGeneration(expected)
        val args = args(HelperMigrationPolicy.CURRENT_VERSION)
        val deferred = CompletableDeferred<IShizuWallUserService?>()
        val connected = AtomicReference<IShizuWallUserService?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (generation.get() != expected || !deferred.isActive || !authorized()) return
                val helper = binder?.takeIf { runCatching { it.pingBinder() }.getOrDefault(false) }
                    ?.let { IShizuWallUserService.Stub.asInterface(it) }
                connected.set(helper)
                deferred.complete(helper)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                val helper = connected.getAndSet(null)
                if (helper != null && service?.asBinder() == helper.asBinder()) invalidate()
                deferred.complete(null)
            }
        }
        var keep = false
        try {
            val version = try {
                if (peekOnly) Shizuku.peekUserService(args, connection)
                else {
                    Shizuku.bindUserService(args, connection)
                    HelperMigrationPolicy.CURRENT_VERSION
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                throw IllegalStateException("Shizuku user service discovery/bind failed [SHIZUKU_BIND_EXCEPTION]: ${failure.javaClass.simpleName}", failure)
            }
            checkGeneration(expected)
            if (peekOnly && version == -1) return null
            check(version >= 0) { "Unknown Shizuku helper version response [SHIZUKU_BIND_EXCEPTION]" }
            val helper = withTimeoutOrNull(BIND_TIMEOUT_MS) { deferred.await() }
            checkGeneration(expected)
            checkNotNull(helper) { "Shizuku user service unavailable within ${BIND_TIMEOUT_MS}ms [SHIZUKU_BIND_TIMEOUT]" }
            check(helper.asBinder().pingBinder()) { "Shizuku helper disconnected [SHIZUKU_BIND_INVALIDATED]" }
            helper.asBinder().linkToDeath({
                if (service?.asBinder() == helper.asBinder()) invalidate()
            }, 0)
            keep = true
            return Bound(helper, version, args, connection)
        } finally {
            if (!keep) {
                deferred.cancel()
                try { Shizuku.unbindUserService(args, connection, false) }
                catch (_: Exception) { Log.w(TAG, "Incomplete helper bind could not be released") }
            }
        }
    }
}
