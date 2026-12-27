package com.aistra.hail.firewall.firewall

import android.content.Context
import android.util.Log
import android.os.SystemClock
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.shell.RootForegroundWatchSession
import com.aistra.hail.firewall.shizuku.IShizuWallForegroundListener
import com.aistra.hail.firewall.shizuku.IShizuWallUserService
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import com.aistra.hail.firewall.ui.MainActivity
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import rikka.shizuku.Shizuku
import org.json.JSONObject

object ForegroundTaskWatcher {

    private const val TAG = "ForegroundTaskWatcher"
    private const val WATCH_COMMAND = "fg-watch"
    private const val KEEPALIVE = "."

    private val health = ForegroundWatchHealth()
    private val metrics = ForegroundWatchMetrics()
    private val focusEvidence = MutableStateFlow(LaunchObservationEvidence.Sample())
    private val shizukuRegistrations = BoundedForegroundRegistration(
        CoroutineScope(SupervisorJob() + Dispatchers.IO), 1_500L
    ) { Log.w(TAG, "Foreground watch registration or retirement failed", it) }
    private val startLock = Mutex()
    // Local ownership shares this monitor. Shizuku IPC runs outside it in a
    // bounded, serialized registration lease and rechecks generation before dispatch.
    private val lifecycleLock = Any()
    val isActive: Boolean get() = health.state.active
    val lastSampleAt: Long get() = health.state.sampleAt
    @Volatile var restartCount: Int = 0
        private set
    @Volatile var observationOnly: Boolean = false
        private set
    @Volatile private var taskConsumer: ((String) -> Unit)? = null
    fun isStale(now: Long = SystemClock.elapsedRealtime()): Boolean = health.stale(now)
    enum class StartReason { START_REQUEST, OBSERVE_EVENTS, STALE_SUBSCRIPTION, MODE_CHANGED, DISCONNECTED }
    private var fallbackSampleAt = -1L
    private var fallbackAvailable = false

    /** Read-only evidence; fallback timestamps never refresh subscription health. */
    fun diagnosticSnapshot(now: Long = SystemClock.elapsedRealtime()): JSONObject = synchronized(lifecycleLock) {
        val active = health.state.active
        val stale = health.stale(now)
        val counts = metrics.snapshot()
        val registration = shizukuRegistrations.snapshot()
        JSONObject().apply {
            put("schema", 2)
            put("active", active)
            put("stale", stale)
            put("subscriptionStale", stale)
            put("observationOnly", observationOnly)
            put("mode", if (observationOnly) "EVENT_OBSERVER" else if (mode != null) "ENFORCING" else "INACTIVE")
            put("status", ForegroundDiagnosticState.status(active, observationOnly, stale, fallbackSampleAt, fallbackAvailable, now))
            put("sampleAgeMs", ForegroundDiagnosticState.age(health.state.sampleAt, now) ?: JSONObject.NULL)
            put("fallbackSampleAgeMs", ForegroundDiagnosticState.age(fallbackSampleAt, now) ?: JSONObject.NULL)
            put("fallbackAvailable", fallbackAvailable)
            put("fallbackFresh", fallbackAvailable && ForegroundDiagnosticState.age(fallbackSampleAt, now)
                ?.let { it < ForegroundMonitorPolicy.WATCHDOG_MS } == true)
            put("watchdogMs", ForegroundMonitorPolicy.WATCHDOG_MS)
            put("fallbackIntervalMs", ForegroundMonitorPolicy.FALLBACK_PROBE_MS)
            put("heartbeatRequired", !observationOnly && mode != null)
            put("fallbackRequired", !observationOnly && mode != null)
            put("visibilityScope", "FOCUSED_TASK_ONLY")
            put("visibleAppsEnumerated", false)
            put("interceptsExternalLaunches", false)
            put("counterScope", "CURRENT_PROCESS")
            put("startAttempts", counts.startAttempts)
            put("plannedStarts", counts.plannedStarts)
            put("recoveryAttempts", counts.recoveryAttempts)
            put("successfulSubscriptions", counts.successfulSubscriptions)
            put("failedStarts", counts.failedStarts)
            put("cancelledStarts", counts.cancelledStarts)
            put("binderInvalidations", counts.binderInvalidations)
            put("subscriptionFailures", counts.subscriptionFailures)
            put("staleRecoveries", counts.staleRecoveries)
            put("disconnectedRecoveries", counts.disconnectedRecoveries)
            put("restarts", restartCount)
            put("restartCounterScope", "CURRENT_PROCESS_START_ATTEMPTS_AFTER_FIRST")
            put("restartCounterDeprecated", true)
            put("startFailures", counts.failedStarts)
            put("lastStartReason", counts.lastStartReason ?: JSONObject.NULL)
            put("startReasons", JSONObject(counts.startReasons))
            put("registrationPhase", registration.phase.name)
            put("registrationGeneration", registration.generation ?: JSONObject.NULL)
            put("registrationWaitBoundMs", 1_500L)
        }
    }

    /** Capture immediately before dispatch. Same-millisecond old focus cannot confirm a new launch. */
    fun launchObservationFence(): LaunchObservationEvidence.Fence = synchronized(lifecycleLock) {
        val sample = focusEvidence.value
        LaunchObservationEvidence.Fence(health.state.generation, sample.sequence, health.state.active)
    }

    /** Reuses an already-running observer. This does not start a service, poll tasks or grant access. */
    suspend fun awaitLaunchObservation(key: String, fence: LaunchObservationEvidence.Fence,
        timeoutMs: Long = 1_500L): LaunchObservationEvidence.Result {
        if (!fence.active) return LaunchObservationEvidence.Result.OBSERVER_UNAVAILABLE
        val observed = withTimeoutOrNull(timeoutMs.coerceIn(1L, 3_000L)) {
            focusEvidence.first { LaunchObservationEvidence.classify(key, fence, it) !=
                LaunchObservationEvidence.Result.NOT_OBSERVED }
        }
        return if (observed == null) LaunchObservationEvidence.Result.NOT_OBSERVED
            else LaunchObservationEvidence.classify(key, fence, observed)
    }

    internal fun recordFallback(owner: Any, sampledAt: Long, available: Boolean) = synchronized(lifecycleLock) {
        if (health.belongsTo(owner)) {
            fallbackSampleAt = sampledAt
            fallbackAvailable = available
        }
    }

    @Volatile
    var mode: WorkingMode? = null
        private set
    private var socket: Socket? = null
    private var reader: Thread? = null
    private var shizukuListener: IShizuWallForegroundListener? = null
    private var shizukuService: IShizuWallUserService? = null
    private var shizukuGeneration: Long? = null
    private var rootOwner: Any? = null

    fun isActiveFor(owner: Any): Boolean = synchronized(lifecycleLock) {
        health.belongsTo(owner) && health.state.active
    }

    suspend fun start(context: Context, owner: Any, observeOnly: Boolean = false,
        reason: StartReason = StartReason.START_REQUEST, onTask: (String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        startLock.withLock {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val working = WorkingMode.fromName(prefs.getString(MainActivity.KEY_WORKING_MODE, null))
            val job = currentCoroutineContext()
            val expectedGeneration = synchronized(lifecycleLock) {
                job.ensureActive()
                stopLocked()
                val generation = health.begin(SystemClock.elapsedRealtime(), owner)
                taskConsumer = onTask
                mode = working
                observationOnly = observeOnly
                metrics.started(generation, reason.name)
                restartCount = (metrics.snapshot().startAttempts - 1).coerceAtLeast(0)
                focusEvidence.value = LaunchObservationEvidence.Sample(generation = generation)
                generation
            }
            try {
                val started = when (working) {
                    WorkingMode.SHIZUKU -> startShizuku(context, owner, expectedGeneration, observeOnly, onTask)
                    WorkingMode.LADB -> startDaemon(context, owner, expectedGeneration, observeOnly, onTask)
                    WorkingMode.ROOT -> {
                        val dex = PerUidFirewall.extractHelperDex(context).absolutePath
                        synchronized(lifecycleLock) {
                            job.ensureActive()
                            if (!isCurrent(owner, expectedGeneration)) false
                            else {
                                val token = Any()
                                rootOwner = token
                                RootForegroundWatchSession.start(dex, token, observeOnly) { line -> dispatch(line, expectedGeneration, onTask) }
                            }
                        }
                    }
                }
                job.ensureActive()
                val accepted = synchronized(lifecycleLock) {
                    if (!health.belongsTo(owner) || health.state.generation != expectedGeneration) {
                        metrics.cancelled(expectedGeneration)
                        false
                    }
                    else health.connected(expectedGeneration, started).also {
                        metrics.completed(expectedGeneration, it)
                        focusEvidence.value = focusEvidence.value.copy(active = it)
                        if (!it) closeResourcesLocked()
                    }
                }
                if (!accepted && health.state.generation == expectedGeneration) onTask("")
                accepted
            } catch (cancelled: CancellationException) {
                synchronized(lifecycleLock) {
                    metrics.cancelled(expectedGeneration)
                    if (health.state.generation == expectedGeneration) stopLocked(owner)
                }
                throw cancelled
            } catch (t: Throwable) {
                if (t !is Exception && t !is LinkageError) throw t
                Log.w(TAG, "Foreground watch failed to start", t)
                val notify = synchronized(lifecycleLock) {
                    if (!health.belongsTo(owner) || health.state.generation != expectedGeneration) false
                    else {
                        health.failed(expectedGeneration)
                        metrics.completed(expectedGeneration, false)
                        focusEvidence.value = focusEvidence.value.copy(active = false)
                        closeResourcesLocked()
                        true
                    }
                }
                if (notify) onTask("")
                false
            }
        }
    }

    /** No owner means an explicit process-wide stop, used by acceptance fault injection. */
    fun stop(owner: Any? = null) = synchronized(lifecycleLock) { stopLocked(owner) }

    private fun stopLocked(owner: Any? = null): Boolean {
        val oldGeneration = health.state.generation
        if (!health.stop(owner)) return false
        metrics.cancelled(oldGeneration)
        focusEvidence.value = LaunchObservationEvidence.Sample(generation = health.state.generation)
        closeResourcesLocked()
        return true
    }

    private fun closeResourcesLocked() {
        when (mode) {
            WorkingMode.SHIZUKU -> shizukuGeneration?.let(shizukuRegistrations::stop)
            WorkingMode.LADB -> {
                try { socket?.close() } catch (_: Exception) { Log.w(TAG, "Watch cleanup failed") }
                socket = null
                reader = null
            }
            WorkingMode.ROOT -> try { rootOwner?.let(RootForegroundWatchSession::stop) } catch (_: Exception) { Log.w(TAG, "Watch cleanup failed") }
            null -> Unit
        }
        shizukuListener = null
        shizukuService = null
        shizukuGeneration = null
        rootOwner = null
        taskConsumer = null
        mode = null
        observationOnly = false
        fallbackSampleAt = -1L
        fallbackAvailable = false
    }

    fun invalidateShizuku() {
        val notify = synchronized(lifecycleLock) {
            if (mode != WorkingMode.SHIZUKU) null
            else {
                val consumer = taskConsumer
                metrics.binderInvalidated()
                metrics.cancelled(health.state.generation)
                health.stop()
                focusEvidence.value = LaunchObservationEvidence.Sample(generation = health.state.generation)
                // Only signal the already-owned worker here. A hung old registration
                // must retire before any replacement; this callback never calls Binder.
                shizukuGeneration?.let(shizukuRegistrations::stop)
                taskConsumer = null
                mode = null
                observationOnly = false
                fallbackSampleAt = -1L
                fallbackAvailable = false
                shizukuListener = null
                shizukuService = null
                shizukuGeneration = null
                consumer
            }
        }
        notify?.invoke("")
    }

    private fun isCurrent(owner: Any, generation: Long): Boolean =
        health.belongsTo(owner) && health.isCurrent(generation)

    private suspend fun startShizuku(context: Context, owner: Any, expectedGeneration: Long, observeOnly: Boolean, onTask: (String) -> Unit): Boolean {
        if (!Shizuku.pingBinder()) return false
        val service = ShizukuUserServiceManager.obtain(context) ?: return false
        if (observeOnly && !ShizukuUserServiceManager.supportsForegroundObserver(service)) return false
        val job = currentCoroutineContext()
        val listener = object : IShizuWallForegroundListener.Stub() {
            override fun onForegroundTask(task: String?) {
                dispatch(task, expectedGeneration, onTask)
            }
        }
        val attached = synchronized(lifecycleLock) {
            job.ensureActive()
            if (!isCurrent(owner, expectedGeneration)) false
            else {
                shizukuService = service
                shizukuListener = listener
                shizukuGeneration = expectedGeneration
                true
            }
        }
        if (!attached) return false
        return shizukuRegistrations.start(expectedGeneration,
            mayStart = { synchronized(lifecycleLock) { isCurrent(owner, expectedGeneration) } },
            start = {
                if (observeOnly) service.startForegroundObserver(listener) else service.startForegroundWatch(listener)
            },
            stop = {
                // A dead binder cannot retain a remote subscription. A live binder
                // whose stop failed remains quarantined until cleanup succeeds.
                if (service.asBinder().isBinderAlive) service.stopForegroundWatch()
            })
    }

    private suspend fun startDaemon(context: Context, owner: Any, expectedGeneration: Long, observeOnly: Boolean, onTask: (String) -> Unit): Boolean {
        val opened = PersistentDaemonManager(context).openStreamingCommand(if (observeOnly) "fg-observe" else WATCH_COMMAND)
        val job = currentCoroutineContext()
        return synchronized(lifecycleLock) {
            if (!job.isActive || !isCurrent(owner, expectedGeneration)) {
                try { opened.close() } catch (_: Exception) { Log.w(TAG, "Watch cleanup failed") }
                job.ensureActive()
                false
            } else {
                socket = opened
                reader = Thread {
                    try {
                        opened.getInputStream().bufferedReader().forEachLine { dispatch(it, expectedGeneration, onTask) }
                    } catch (_: Exception) {
                    } finally {
                        val notify = synchronized(lifecycleLock) {
                            if (socket !== opened) false
                            else {
                                socket = null
                                reader = null
                                markSubscriptionFailed(expectedGeneration)
                            }
                        }
                        try { opened.close() } catch (_: Exception) { Log.w(TAG, "Watch cleanup failed") }
                        if (notify) onTask("")
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                true
            }
        }
    }

    private fun dispatch(line: String?, expectedGeneration: Long, onTask: (String) -> Unit) {
        if (!health.isCurrent(expectedGeneration)) return
        val value = line?.trim().orEmpty()
        if (value.isEmpty() || value == KEEPALIVE) return
        if (value.startsWith("Error (code 2):")) {
            // A focus transition is a healthy empty sample in both modes. Revoke
            // temporary access immediately without restarting the subscription.
            if (recordFocus(expectedGeneration, null)) onTask("")
            return
        }
        if (value.startsWith("Error", ignoreCase = true)) {
            Log.w(TAG, "Foreground watch helper stopped")
            if (markSubscriptionFailed(expectedGeneration)) onTask("")
            return
        }
        val task = ForegroundTaskProbe.parse(value)
        if (task == null) {
            if (markSubscriptionFailed(expectedGeneration)) onTask("")
        } else if (recordFocus(expectedGeneration, task)) onTask(task)
    }

    private fun recordFocus(generation: Long, key: String?): Boolean = synchronized(lifecycleLock) {
        val now = SystemClock.elapsedRealtime()
        if (!health.sample(generation, now)) return@synchronized false
        val previous = focusEvidence.value
        focusEvidence.value = LaunchObservationEvidence.Sample(generation, previous.sequence + 1, key,
            now, health.state.active)
        true
    }

    private fun markSubscriptionFailed(generation: Long): Boolean = synchronized(lifecycleLock) {
        if (!health.failed(generation)) return@synchronized false
        // Failure during registration is a failed start; later stream loss is separate.
        val before = metrics.snapshot().failedStarts
        metrics.completed(generation, false)
        if (metrics.snapshot().failedStarts == before) metrics.subscriptionFailed()
        focusEvidence.value = focusEvidence.value.copy(active = false)
        true
    }
}
