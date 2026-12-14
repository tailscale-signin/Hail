package com.aistra.hail.app

import android.content.pm.ApplicationInfo
import android.os.SystemClock
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.utils.AppIconCache
import com.aistra.hail.utils.AppRisks
import com.aistra.hail.utils.AppSearchIndex
import com.aistra.hail.utils.DecisionLog
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.PackageLookup
import com.aistra.hail.utils.ShizukuConnection
import com.aistra.hail.utils.SharedLoad
import com.aistra.hail.utils.RefreshSignals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale

/**
 * UI metadata only. AppManager/PackageLookup still perform fresh reads before and after mutations.
 * A single loader serves Home and Apps; dirty packages are refreshed without rereading the inventory.
 */
object AppMetadataRepository {
    private const val MAX_SNAPSHOT_AGE_MS = 30_000L
    private val loads = Mutex()
    private val shared = SharedLoad<Unit, Snapshot>(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    private val dirty = SnapshotInvalidations()
    private val managed = linkedSetOf<String>()
    private val changes = RefreshSignals()
    val invalidations = changes.changes
    @Volatile private var cached: Snapshot? = null

    data class Key(val mode: String, val user: Int, val locale: String, val backendGeneration: Long,
                   val backendStatus: ShizukuConnection.Status)

    class Metadata internal constructor(
        val record: HPackages.UserPackage,
        val info: ApplicationInfo,
        private val labelValue: Lazy<String>,
        val state: AppInfo.State,
        private val riskValue: Lazy<AppRisk>,
        private val searchValue: Lazy<AppSearchIndex>,
        val iconVersion: Long,
        private val times: Lazy<Pair<Long, Long>>
    ) {
        // Resolved only by the worker-side Home/Apps row preparation, never adapter binding.
        val label get() = labelValue.value
        val risk get() = riskValue.value
        val search get() = searchValue.value
        val firstInstallTime get() = times.value.first
        val lastUpdateTime get() = times.value.second
        internal fun reuseLabel() = labelValue
        internal fun reuseSearch() = searchValue
        internal fun reuseTimes() = times
    }

    class Snapshot internal constructor(val key: Key, val entries: Map<String, Metadata>, val capturedAt: Long,
                                        internal val roleEvidence: AppRisks.Snapshot) {
        // Filter these lists without sorting them again for each query. Date metadata stays lazy.
        private val ordered = mutableMapOf<String, List<Metadata>>()
        private val sorting = Mutex()

        suspend fun sorted(sort: String): List<Metadata> = sorting.withLock {
            ordered[sort] ?: withContext(Dispatchers.IO) {
                val source = entries.values.toList()
                val collator = Collator.getInstance(Locale.forLanguageTag(key.locale))
                val byName = Comparator<Metadata> { first, second ->
                    collator.compare(first.label, second.label).takeIf { it != 0 }
                        ?: first.info.packageName.compareTo(second.info.packageName)
                }
                when (sort) {
                    HailData.SORT_INSTALL -> source.sortedBy { it.firstInstallTime }
                    HailData.SORT_UPDATE -> source.sortedByDescending { it.lastUpdateTime }
                    HailData.SORT_RISK_RECOMMENDED, HailData.SORT_RISK_UNSAFE -> source.sortedWith(
                        AppRiskOrdering.comparator(sort == HailData.SORT_RISK_UNSAFE, { it.risk.level }, byName))
                    else -> source.sortedWith(byName)
                }
            }.also { ordered[sort] = it }
        }
    }

    /** Reuse already-loaded presentation data only; never use it to authorize a state change. */
    internal fun cachedLabel(info: ApplicationInfo): String? {
        val snapshot = cached ?: return null
        if (snapshot.key.locale != Locale.getDefault().toLanguageTag() || snapshot.key.user != HPackages.myUserId) return null
        val entry = snapshot.entries[info.packageName] ?: return null
        val label = entry.reuseLabel()
        return if (sameLabelSource(entry.info, info) && label.isInitialized()) label.value else null
    }

    fun invalidate(packages: Collection<String>? = null, metadataChanged: Boolean = false,
                   coalesce: Boolean = false) {
        if (packages != null && packages.isEmpty()) return
        PackageLookup.invalidateCachedAbsence(packages)
        dirty.invalidate(packages, metadataChanged)
        // Mark dirty immediately even when the UI notification is delayed for a broadcast burst.
        changes.request(coalesce)
    }

    private fun key(): Key {
        val backend = ShizukuConnection.state.value
        return Key(HailData.workingMode, HPackages.myUserId, Locale.getDefault().toLanguageTag(),
            backend.generation, backend.status)
    }

    suspend fun snapshot(forceRefresh: Boolean = false, refreshRoles: Boolean = false): Snapshot {
        val trace = DecisionLog.begin("metadata", "snapshot")
        trace?.event("snapshot_started", null, "forceRefresh" to forceRefresh, "refreshRoles" to refreshRoles)
        // Preserve direct lookup for managed packages omitted by an OEM's inventory.
        // Read Hail's mutable membership only on its owning main thread.
        val requested = withContext(Dispatchers.Main.immediate) { HailData.checkedList.map { it.packageName } }
        val added = synchronized(managed) { requested.filter { managed.add(it) } }
        if (added.isNotEmpty()) dirty.invalidate(added)
        if (forceRefresh) dirty.invalidate()
        if (refreshRoles) dirty.invalidateRoles()
        var attempt = 0
        while (true) {
            attempt++
            val waitStarted = if (trace != null) SystemClock.elapsedRealtime() else 0L
            trace?.event("load_wait_started", null, "attempt" to attempt)
            val result = try {
                shared.await(Unit) { loadSnapshot() }
            } catch (cancelled: CancellationException) {
                trace?.event("snapshot_cancelled", null, "attempt" to attempt)
                throw cancelled
            } catch (error: Exception) {
                trace?.error("snapshot_failed", null, error)
                throw error
            }
            trace?.event("load_wait_complete", null, "attempt" to attempt,
                "waitMs" to (SystemClock.elapsedRealtime() - waitStarted))
            // An invalidation can race the completion/consumer handoff of a shared load.
            if (result.key == key() && dirty.request() == null) {
                trace?.event("snapshot_ready", null, "attempts" to attempt, "entries" to result.entries.size,
                    "snapshotAgeMs" to (SystemClock.elapsedRealtime() - result.capturedAt))
                return result
            }
            trace?.event("snapshot_retry", null, "reason" to "Snapshot changed before consumer handoff")
        }
    }

    private suspend fun loadSnapshot(): Snapshot {
        val trace = DecisionLog.begin("metadata", "load")
        val lockStarted = if (trace != null) SystemClock.elapsedRealtime() else 0L
        return loads.withLock {
            trace?.event("load_started", null, "lockWaitMs" to (SystemClock.elapsedRealtime() - lockStarted))
            var pass = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val requestedKey = key()
                val previous = cached?.takeIf { it.key == requestedKey }
                val stale = previous == null || SystemClock.elapsedRealtime() - previous.capturedAt >= MAX_SNAPSHOT_AGE_MS
                val request = dirty.request(forceFull = stale)
                if (request == null) {
                    trace?.event("cache_hit", null, "entries" to previous?.entries?.size,
                        "snapshotAgeMs" to previous?.let { SystemClock.elapsedRealtime() - it.capturedAt })
                    return@withLock requireNotNull(previous)
                }
                pass++
                val passStarted = if (trace != null) SystemClock.elapsedRealtime() else 0L
                var inventoryRequests = 0
                var directLookupRequests = 0
                trace?.event("load_pass_started", null, "pass" to pass, "path" to when {
                    request.full || previous == null -> "full"
                    request.packages.isEmpty() -> "roles_only"
                    else -> "incremental"
                }, "dirtyPackages" to request.packages.size,
                    "metadataChanges" to request.packages.values.count { it }, "stale" to stale)
                val next = withContext(Dispatchers.IO) {
                    val risks = AppRisks.snapshot()
                    // Screen resume checks only Home/IME/admin role evidence. If it is unchanged,
                    // preserve the existing rows, sort/search caches and original inventory age.
                    if (!request.full && previous != null && request.packages.isEmpty() &&
                        risks.hasSameRoles(previous.roleEvidence)) return@withContext previous
                    val lookup = PackageLookup(requestedKey.mode)
                    val records = refreshSnapshotRecords(
                        previous = previous?.entries?.mapValues { it.value.record }, request = request,
                        required = synchronized(managed) { managed.toList() },
                        installed = { it.installed && it.info != null },
                        // Root inventory materialization reads an exact setting for every disabled
                        // package. Direct dirty lookups already share its lazy shell inventory.
                        allowBulkInventory = requestedKey.mode != HailData.MODE_SU_DISABLE,
                        // Count repository requests, not individual Binder calls; never log an inventory.
                        inventory = { includeRetainedSystem ->
                            if (trace != null) inventoryRequests++
                            lookup.all(includeRetainedSystem)
                        },
                        find = {
                            if (trace != null) directLookupRequests++
                            lookup.find(it)?.takeIf { record -> record.info != null }
                        })
                    val sameRoles = previous?.roleEvidence?.let(risks::hasSameRoles) == true
                    val metadata = records.mapNotNull { (pkg, record) ->
                        currentCoroutineContext().ensureActive()
                        val info = record.info ?: return@mapNotNull null
                        val existing = previous?.entries?.get(pkg)
                        if (existing != null && existing.record === record && sameRoles && request.packages[pkg] != true)
                            return@mapNotNull pkg to existing
                        val old = existing?.takeIf {
                            request.packages[pkg] != true && sameLabelSource(it.info, info)
                        }
                        // A Home refresh must not open label resources for every unrelated installed app.
                        val label = old?.reuseLabel() ?: lazy {
                            runCatching { info.loadLabel(app.packageManager).toString() }.getOrDefault(pkg)
                        }
                        val times = old?.reuseTimes() ?: lazy {
                            HPackages.getUnhiddenPackageInfoOrNull(pkg)?.let { it.firstInstallTime to it.lastUpdateTime } ?: (0L to 0L)
                        }
                        pkg to Metadata(record, info, label, AppManager.state(record, requestedKey.mode),
                            lazy { risks.classify(info) }, old?.reuseSearch() ?: lazy { AppSearchIndex(pkg, label.value) },
                            AppIconCache.displayVersion(pkg), times)
                    }.toMap()
                    val capturedAt = if (request.full || previous == null) SystemClock.elapsedRealtime()
                        else previous.capturedAt
                    Snapshot(requestedKey, metadata, capturedAt, risks)
                }
                trace?.event("load_pass_complete", null, "pass" to pass,
                    "durationMs" to (SystemClock.elapsedRealtime() - passStarted),
                    "inventoryRequests" to inventoryRequests, "directLookupRequests" to directLookupRequests,
                    "entries" to next.entries.size, "sameSnapshot" to (next === previous))
                // A binder replacement, locale/mode change or package event invalidates an in-flight read.
                if (key() != requestedKey) {
                    trace?.event("load_retry", null, "pass" to pass, "reason" to "Snapshot key changed during read")
                    dirty.invalidate()
                    continue
                }
                // Keep completed reads even when another package changed in flight. The journal
                // retains newer events and the next pass rereads only those affected packages.
                cached = next
                if (!dirty.commit(request)) {
                    trace?.event("load_retry", null, "pass" to pass, "reason" to "Newer invalidations remain")
                    continue
                }
                trace?.event("load_complete", null, "passes" to pass, "entries" to next.entries.size)
                return@withLock next
            }
            @Suppress("UNREACHABLE_CODE") error("Unreachable")
        }
    }

    private fun sameLabelSource(a: ApplicationInfo, b: ApplicationInfo) =
        a.sourceDir == b.sourceDir && a.publicSourceDir == b.publicSourceDir && a.labelRes == b.labelRes &&
            a.nonLocalizedLabel == b.nonLocalizedLabel && a.icon == b.icon
}
