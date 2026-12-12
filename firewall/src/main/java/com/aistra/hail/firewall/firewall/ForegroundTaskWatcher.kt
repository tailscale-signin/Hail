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
import rikka.shizuku.Shizuku
import org.json.JSONObject

object ForegroundTaskWatcher {

    private const val TAG = "ForegroundTaskWatcher"
    private const val WATCH_COMMAND = "fg-watch"
    private const val KEEPALIVE = "."

    private val health = ForegroundWatchHealth()
    private val startLock = Mutex()
    // Registration and teardown share this monitor. Suspending helper discovery and
    // opening sockets happen outside it, then recheck their generation before attaching.
    private val lifecycleLock = Any()
    val isActive: Boolean get() = health.state.active
    val lastSampleAt: Long get() = health.state.sampleAt
    @Volatile var restartCount: Int = 0
        private set
    private var hasStarted = false
    @Volatile var observationOnly: Boolean = false
        private set
    @Volatile private var taskConsumer: ((String) -> Unit)? = null
    fun isStale(now: Long = SystemClock.elapsedRealtime()): Boolean = health.stale(now)
    enum class StartReason { START_REQUEST, OBSERVE_EVENTS, STALE_SUBSCRIPTION, MODE_CHANGED, DISCONNECTED }
    private val restartReasons = linkedMapOf<StartReason, Int>()
    private var lastStartReason: StartReason? = null
    private var startFailures = 0
    private var fallbackSampleAt = -1L
    private var fallbackAvailable = false

    /** Read-only evidence; fallback timestamps never refresh subscription health. */
    fun diagnosticSnapshot(now: Long = SystemClock.elapsedRealtime()): JSONObject = synchronized(lifecycleLock) {
        val active = health.state.active
        val stale = health.stale(now)
        JSONObject().apply {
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
            put("restarts", restartCount)
            put("restartCounterScope", "CURRENT_PROCESS_START_ATTEMPTS_AFTER_FIRST")
            put("startFailures", startFailures)
            put("lastStartReason", lastStartReason?.name ?: JSONObject.NULL)
            put("restartReasons", JSONObject().apply { restartReasons.forEach { (reason, count) -> put(reason.name, count) } })
        }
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
                if (hasStarted) {
                    restartCount++
                    restartReasons[reason] = (restartReasons[reason] ?: 0) + 1
                }
                lastStartReason = reason
                hasStarted = true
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
                    if (!health.belongsTo(owner) || health.state.generation != expectedGeneration) false
                    else health.connected(expectedGeneration, started).also {
                        if (!it) { startFailures++; closeResourcesLocked() }
                    }
                }
                if (!accepted && health.state.generation == expectedGeneration) onTask("")
                accepted
            } catch (cancelled: CancellationException) {
                synchronized(lifecycleLock) {
                    if (health.state.generation == expectedGeneration) stopLocked(owner)
                }
                throw cancelled
            } catch (t: Exception) {
                Log.w(TAG, "Foreground watch failed to start", t)
                val notify = synchronized(lifecycleLock) {
                    if (!health.belongsTo(owner) || health.state.generation != expectedGeneration) false
                    else { health.failed(expectedGeneration); startFailures++; closeResourcesLocked(); true }
                }
                if (notify) onTask("")
                false
            }
        }
    }

    /** No owner means an explicit process-wide stop, used by acceptance fault injection. */
    fun stop(owner: Any? = null) = synchronized(lifecycleLock) { stopLocked(owner) }

    private fun stopLocked(owner: Any? = null): Boolean {
        if (!health.stop(owner)) return false
        closeResourcesLocked()
        return true
    }

    private fun closeResourcesLocked() {
        when (mode) {
            WorkingMode.SHIZUKU -> runCatching { shizukuService?.stopForegroundWatch() }
            WorkingMode.LADB -> {
                runCatching { socket?.close() }
                socket = null
                reader = null
            }
            WorkingMode.ROOT -> runCatching { rootOwner?.let(RootForegroundWatchSession::stop) }
            null -> Unit
        }
        shizukuListener = null
        shizukuService = null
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
                health.stop()
                // The manager owns retiring the invalidated helper. Do not bind or
                // issue IPC from its binder invalidation callback.
                taskConsumer = null
                mode = null
                observationOnly = false
                fallbackSampleAt = -1L
                fallbackAvailable = false
                shizukuListener = null
                shizukuService = null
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
        return synchronized(lifecycleLock) {
            job.ensureActive()
            if (!isCurrent(owner, expectedGeneration)) false
            else {
                shizukuService = service
                shizukuListener = listener
                if (observeOnly) service.startForegroundObserver(listener) else service.startForegroundWatch(listener)
                true
            }
        }
    }

    private suspend fun startDaemon(context: Context, owner: Any, expectedGeneration: Long, observeOnly: Boolean, onTask: (String) -> Unit): Boolean {
        val opened = PersistentDaemonManager(context).openStreamingCommand(if (observeOnly) "fg-observe" else WATCH_COMMAND)
        val job = currentCoroutineContext()
        return synchronized(lifecycleLock) {
            if (!job.isActive || !isCurrent(owner, expectedGeneration)) {
                runCatching { opened.close() }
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
                                health.failed(expectedGeneration)
                            }
                        }
                        runCatching { opened.close() }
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
            if (health.sample(expectedGeneration, SystemClock.elapsedRealtime())) onTask("")
            return
        }
        if (value.startsWith("Error", ignoreCase = true)) {
            Log.w(TAG, "Foreground watch helper stopped")
            if (health.failed(expectedGeneration)) onTask("")
            return
        }
        val task = ForegroundTaskProbe.parse(value)
        if (task == null) {
            if (health.failed(expectedGeneration)) onTask("")
        } else if (health.sample(expectedGeneration, SystemClock.elapsedRealtime())) onTask(task)
    }
}
