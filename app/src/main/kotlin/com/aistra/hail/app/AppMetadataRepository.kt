package com.aistra.hail.app

import android.content.pm.ApplicationInfo
import android.os.SystemClock
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.utils.AppIconCache
import com.aistra.hail.utils.AppRisks
import com.aistra.hail.utils.AppSearchIndex
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.PackageLookup
import com.aistra.hail.utils.ShizukuConnection
import com.aistra.hail.utils.SharedLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val invalidations = changes.asSharedFlow()
    @Volatile private var cached: Snapshot? = null

    data class Key(val mode: String, val user: Int, val locale: String, val backendGeneration: Long,
                   val backendStatus: ShizukuConnection.Status)

    class Metadata internal constructor(
        val record: HPackages.UserPackage,
        val info: ApplicationInfo,
        val label: String,
        val state: AppInfo.State,
        val risk: AppRisk,
        val search: AppSearchIndex,
        val iconVersion: Long,
        private val times: Lazy<Pair<Long, Long>>
    ) {
        val firstInstallTime get() = times.value.first
        val lastUpdateTime get() = times.value.second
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

    fun invalidate(packages: Collection<String>? = null, metadataChanged: Boolean = false) {
        if (packages != null && packages.isEmpty()) return
        dirty.invalidate(packages, metadataChanged)
        changes.tryEmit(Unit)
    }

    private fun key(): Key {
        val backend = ShizukuConnection.state.value
        return Key(HailData.workingMode, HPackages.myUserId, Locale.getDefault().toLanguageTag(),
            backend.generation, backend.status)
    }

    suspend fun snapshot(forceRefresh: Boolean = false, refreshRoles: Boolean = false): Snapshot {
        // Preserve direct lookup for managed packages omitted by an OEM's inventory.
        // Read Hail's mutable membership only on its owning main thread.
        val requested = withContext(Dispatchers.Main.immediate) { HailData.checkedList.map { it.packageName } }
        val added = synchronized(managed) { requested.filter { managed.add(it) } }
        if (added.isNotEmpty()) dirty.invalidate(added)
        if (forceRefresh) dirty.invalidate()
        if (refreshRoles) dirty.invalidateRoles()
        while (true) {
            val result = shared.await(Unit) { loadSnapshot() }
            // An invalidation can race the completion/consumer handoff of a shared load.
            if (result.key == key() && dirty.request() == null) return result
        }
    }

    private suspend fun loadSnapshot(): Snapshot {
        return loads.withLock {
            while (true) {
                currentCoroutineContext().ensureActive()
                val requestedKey = key()
                val previous = cached?.takeIf { it.key == requestedKey }
                val stale = previous == null || SystemClock.elapsedRealtime() - previous.capturedAt >= MAX_SNAPSHOT_AGE_MS
                val request = dirty.request(forceFull = stale) ?: return@withLock requireNotNull(previous)
                val next = withContext(Dispatchers.IO) {
                    val risks = AppRisks.snapshot()
                    // Screen resume checks only Home/IME/admin role evidence. If it is unchanged,
                    // preserve the existing rows, sort/search caches and original inventory age.
                    if (!request.full && previous != null && request.packages.isEmpty() &&
                        risks.hasSameRoles(previous.roleEvidence)) return@withContext previous
                    val lookup = PackageLookup(requestedKey.mode)
                    val records = if (request.full || previous == null) lookup.all(includeRetainedSystem = true).toMutableMap().apply {
                        val required = synchronized(managed) { managed.toList() }
                        for (pkg in required) {
                            currentCoroutineContext().ensureActive()
                            if (get(pkg)?.installed != true) lookup.find(pkg)?.let { put(pkg, it) }
                        }
                    }
                    else previous.entries.mapValuesTo(linkedMapOf()) { it.value.record }.apply {
                        request.packages.keys.forEach { pkg ->
                            currentCoroutineContext().ensureActive()
                            val record = lookup.find(pkg)
                            if (record?.info == null) remove(pkg) else put(pkg, record)
                        }
                    }
                    val metadata = records.mapNotNull { (pkg, record) ->
                        currentCoroutineContext().ensureActive()
                        val info = record.info ?: return@mapNotNull null
                        val old = previous?.entries?.get(pkg)?.takeIf {
                            request.packages[pkg] != true && sameLabelSource(it.info, info)
                        }
                        val label = old?.label ?: runCatching { info.loadLabel(app.packageManager).toString() }.getOrDefault(pkg)
                        val times = old?.reuseTimes() ?: lazy {
                            HPackages.getUnhiddenPackageInfoOrNull(pkg)?.let { it.firstInstallTime to it.lastUpdateTime } ?: (0L to 0L)
                        }
                        pkg to Metadata(record, info, label, AppManager.state(record, requestedKey.mode),
                            risks.classify(info), old?.search ?: AppSearchIndex(pkg, label), AppIconCache.displayVersion(pkg), times)
                    }.toMap()
                    val capturedAt = if (request.full || previous == null) SystemClock.elapsedRealtime()
                        else previous.capturedAt
                    Snapshot(requestedKey, metadata, capturedAt, risks)
                }
                // A binder replacement, locale/mode change or package event invalidates an in-flight read.
                if (key() != requestedKey) { dirty.invalidate(); continue }
                if (!dirty.commit(request)) continue
                cached = next
                return@withLock next
            }
            @Suppress("UNREACHABLE_CODE") error("Unreachable")
        }
    }

    private fun sameLabelSource(a: ApplicationInfo, b: ApplicationInfo) =
        a.sourceDir == b.sourceDir && a.publicSourceDir == b.publicSourceDir && a.labelRes == b.labelRes &&
            a.nonLocalizedLabel == b.nonLocalizedLabel && a.icon == b.icon
}
