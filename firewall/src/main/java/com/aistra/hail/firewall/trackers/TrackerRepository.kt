package com.aistra.hail.firewall.trackers

import android.content.Context
import android.os.SystemClock
import android.os.Process
import com.aistra.hail.firewall.utils.AppKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/** Process-local, sequential work queue shared by Apps, Firewall, detail sheets and scheduled work. */
object TrackerRepository {
    private const val MAX_PENDING = 1024
    private const val VALIDATED_FOR_MS = 60_000L
    private val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "HailTrackerScan").apply {
            isDaemon = true
        }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()
    private val mutableResults = MutableStateFlow<Map<String, TrackerScanner.ScanResult>>(emptyMap())
    val results: StateFlow<Map<String, TrackerScanner.ScanResult>> = mutableResults.asStateFlow()
    private val pending = LinkedHashMap<String, Request>()
    private val generations = HashMap<String, Long>()
    private val validatedAt = HashMap<String, Long>()
    private val dirty = HashSet<String>()
    private val forgotten = HashSet<String>()
    private var running: Request? = null
    private var draining = false
    private val admission = TrackerScanAdmission()

    private data class Request(
        val context: Context, val packageName: String, val userId: Int, val generation: Long,
        var priority: Boolean, var forced: Boolean, var refresh: Boolean,
        val reply: CompletableDeferred<TrackerScanAttempt> = CompletableDeferred(),
    ) { val key: String = AppKey.of(userId, packageName) }

    @Suppress("UNUSED_PARAMETER")
    fun cached(context: Context, packageName: String, userId: Int = 0): TrackerScanner.ScanResult? =
        results.value[AppKey.of(userId, packageName)]

    fun request(context: Context, packageName: String, userId: Int = 0, priority: Boolean = false) {
        if (!TrackerPreferences.automaticScanning(context)) return
        enqueue(context, packageName, userId, priority, force = false, useRecent = true)
    }

    /** Manual list actions pass force=true. Awaiting each item keeps the queue and memory bounded. */
    fun requestAll(context: Context, apps: Collection<Pair<String, Int>>, force: Boolean = false) {
        val appContext = context.applicationContext
        val snapshot = apps.distinct()
        scope.launch {
            for ((name, user) in snapshot) {
                if (!force && !TrackerPreferences.automaticScanning(appContext)) break
                if (force) scan(appContext, name, user) else
                    enqueue(appContext, name, user, priority = false, force = false, useRecent = false).await()
            }
        }
    }

    /** Freeze and launch paths defer background admission, without blocking their calling thread.
     * An already running scan may finish; explicit user scans remain available.
     */
    fun pauseAutomaticAdmission(): AutoCloseable = admission.pause {
        scope.launch { synchronized(lock) { startDrainLocked() } }
    }

    internal suspend fun scanAutomatically(context: Context, packageName: String, userId: Int): TrackerScanner.ScanResult =
        TrackerScanRetry.currentInstallation {
            enqueue(context, packageName, userId, priority = false, force = false, useRecent = false).await()
        }

    /** Explicit requests run even when automatic scanning is disabled and join any existing scan. */
    suspend fun scan(context: Context, packageName: String, userId: Int = 0, priority: Boolean = false,
        refresh: Boolean = false): TrackerScanner.ScanResult = TrackerScanRetry.currentInstallation {
        enqueue(context, packageName, userId, priority, force = true, useRecent = false, refresh = refresh).await()
    }

    private fun enqueue(context: Context, packageName: String, userId: Int, priority: Boolean,
        force: Boolean, useRecent: Boolean, refresh: Boolean = false): CompletableDeferred<TrackerScanAttempt> = synchronized(lock) {
        if (packageName.isBlank() || userId < 0) return@synchronized CompletableDeferred(TrackerScanAttempt(TrackerScanner.ScanResult.Failed))
        val key = AppKey.of(userId, packageName)
        var generation = generations[key] ?: 0L
        running?.takeIf { it.key == key && it.generation == generation && (!refresh || it.refresh) }?.let {
            it.forced = it.forced || force
            return@synchronized it.reply
        }
        pending[key]?.takeIf { it.generation == generation }?.let {
            it.priority = it.priority || priority
            it.forced = it.forced || force
            it.refresh = it.refresh || refresh
            startDrainLocked()
            return@synchronized it.reply
        }
        if (refresh && running?.key == key) {
            generation++
            generations[key] = generation
        }
        if (useRecent && key !in dirty && SystemClock.elapsedRealtime() - (validatedAt[key] ?: -VALIDATED_FOR_MS) < VALIDATED_FOR_MS) {
            mutableResults.value[key]?.let { return@synchronized CompletableDeferred(TrackerScanAttempt(it)) }
        }
        if (pending.size >= MAX_PENDING) {
            // Row prefetch is best effort. Make room for an explicit/visible request without spawning parallel scans.
            val replace = if (priority || force) pending.entries.firstOrNull { !it.value.priority && !it.value.forced } else null
            if (replace == null) return@synchronized CompletableDeferred(TrackerScanAttempt(TrackerScanner.ScanResult.Failed))
            pending.remove(replace.key)?.reply?.complete(TrackerScanAttempt(TrackerScanner.ScanResult.Failed))
        }
        val request = Request(context.applicationContext, packageName, userId, generation, priority, force, refresh)
        pending[key] = request
        startDrainLocked()
        request.reply
    }

    // Only an eligible request can start a worker; releasing the last pause or
    // promoting a queued automatic request to explicit wakes the same queue.
    private fun startDrainLocked() {
        if (!draining && pending.values.any { admission.canStart(it.forced) }) {
            draining = true
            scope.launch { drain() }
        }
    }

    private suspend fun drain() {
        while (true) {
            val request = synchronized(lock) {
                val next = pending.entries.firstOrNull { it.value.priority && admission.canStart(it.value.forced) }
                    ?: pending.entries.firstOrNull { admission.canStart(it.value.forced) }
                if (next == null) {
                    running = null
                    draining = false
                    return
                }
                pending.remove(next.key)
                next.value.also { running = it }
            }
            val shouldRun = request.forced || TrackerPreferences.automaticScanning(request.context)
            val outcome = if (shouldRun) {
                val mustForget: Boolean
                val bypassCache: Boolean
                synchronized(lock) {
                    mustForget = forgotten.remove(request.key)
                    bypassCache = dirty.remove(request.key) || request.refresh
                }
                try {
                    if (mustForget) TrackerScanner.invalidateDisk(request.context, request.packageName, request.userId, forget = true)
                    TrackerScanAttempt(TrackerScanner.performScan(request.context, request.packageName, request.userId, bypassCache) { persist ->
                        // The generation check and writes are atomic relative to uninstall/invalidation.
                        synchronized(lock) { if ((generations[request.key] ?: 0L) == request.generation) persist() }
                    })
                } catch (_: TrackerScanSupersededException) {
                    TrackerScanAttempt(TrackerScanner.ScanResult.Failed, superseded = true)
                } catch (cancelled: CancellationException) {
                    synchronized(lock) {
                        running = null
                        draining = false
                        request.reply.cancel(cancelled)
                        startDrainLocked()
                    }
                    throw cancelled
                } catch (_: Exception) {
                    synchronized(lock) {
                        if (mustForget) forgotten.add(request.key)
                    }
                    TrackerScanAttempt(TrackerScanner.ScanResult.Failed)
                }
            } else TrackerScanAttempt(TrackerScanner.ScanResult.Failed)
            synchronized(lock) {
                val superseded = outcome.superseded || (generations[request.key] ?: 0L) != request.generation
                if (shouldRun && !superseded) {
                    mutableResults.value = mutableResults.value + (request.key to outcome.result)
                    validatedAt[request.key] = SystemClock.elapsedRealtime()
                } else if (superseded) {
                    mutableResults.value = mutableResults.value - request.key
                    validatedAt.remove(request.key)
                }
                running = null
                request.reply.complete(outcome.copy(superseded = superseded))
            }
        }
    }

    /** Retains the last complete scan so an app update can show added and removed SDKs. */
    @Suppress("UNUSED_PARAMETER")
    fun invalidate(context: Context, packageName: String, userId: Int? = null, refresh: Boolean = false) {
        synchronized(lock) {
            val keys = if (userId != null) setOf(AppKey.of(userId, packageName)) else
                (mutableResults.value.keys + pending.keys + generations.keys + listOfNotNull(running?.key))
                    .filterTo(linkedSetOf()) { AppKey.packageOf(it) == packageName }
            keys.forEach { key ->
                generations[key] = (generations[key] ?: 0L) + 1
                if (refresh) dirty.add(key)
                validatedAt.remove(key)
                pending.remove(key)?.reply?.complete(TrackerScanAttempt(TrackerScanner.ScanResult.Failed, superseded = true))
            }
            mutableResults.value = mutableResults.value - keys
        }
        // APK fingerprints also invalidate disk records after process death, without discarding history.
    }

    /** Catalog revisions invalidate positive and empty results together, including in-flight work. */
    internal fun invalidateCatalog() {
        synchronized(lock) {
            val keys = mutableResults.value.keys + pending.keys + generations.keys + listOfNotNull(running?.key)
            keys.forEach { key -> generations[key] = (generations[key] ?: 0L) + 1L }
            pending.values.forEach { it.reply.complete(TrackerScanAttempt(TrackerScanner.ScanResult.Failed, superseded = true)) }
            pending.clear()
            validatedAt.clear()
            mutableResults.value = emptyMap()
            // Disk records keep their old catalog fingerprint. They cannot be reused or reported
            // as APK changes after this update; TrackerHistory requires an equal catalog stamp.
        }
    }

    /** A real uninstall begins a new history; package replacement must use invalidate instead. */
    fun forget(context: Context, packageName: String, userId: Int) {
        invalidate(context, packageName, userId)
        val key = AppKey.of(userId, packageName)
        synchronized(lock) { forgotten.add(key) }
        scope.launch {
            synchronized(lock) {
                // A scan already consuming this marker will perform the deletion before scanning.
                if (!forgotten.remove(key)) return@launch
                TrackerScanner.invalidateDisk(context.applicationContext, packageName, userId, forget = true)
            }
        }
    }
}
