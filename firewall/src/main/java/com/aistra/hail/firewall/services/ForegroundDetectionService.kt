package com.aistra.hail.firewall.services

import android.app.Notification
import android.app.Service
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.content.pm.ServiceInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.shell.ShellExecutor
import com.aistra.hail.firewall.shell.ShellExecutorProvider
import com.aistra.hail.firewall.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import android.util.Log
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.FirewallReconciler
import com.aistra.hail.firewall.utils.FirewallControlPresentation
import com.aistra.hail.firewall.utils.FirewallControlRequests
import com.aistra.hail.firewall.utils.FirewallNotificationControls
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.utils.ShizukuPackageResolver
import com.aistra.hail.firewall.firewall.FirewallCommands
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.firewall.ForegroundPolicy
import com.aistra.hail.firewall.firewall.ForegroundMonitorPolicy
import com.aistra.hail.firewall.privacy.FirewallPrivacy
import com.aistra.hail.firewall.privacy.ForegroundPrivacyEvents
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.receivers.ScreenLockModeReceiver
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import kotlinx.coroutines.flow.collect

class ForegroundDetectionService : Service() {

    companion object {
        private const val TAG = "ForegroundDetection"
        private const val CHANNEL_ID = "smart_foreground_channel"
        private const val NOTIFICATION_ID = 4002
        private const val RECONCILE_INTERVAL_MS = 3000L
        const val KEY_TEMPORARY_PACKAGES = "firewall_temporary_packages"
        const val KEY_PROTECTION_ERROR = "firewall_foreground_protection_error"

        private const val POWER_OBSERVER_RETRY_MS = 60_000L
        private const val RETRY_DELAY_MS = 300L
        private const val BLOCK_CONFIRM_DELAY_MS = 900L
        private val SMART_MODES = setOf(FirewallMode.SMART_FOREGROUND, FirewallMode.HYBRID)
        private val lifecycle = ForegroundDetectionLifecycle()
        private val mainHandler = Handler(Looper.getMainLooper())
        private var instance: ForegroundDetectionService? = null

        private val OVERLAY_PACKAGES = setOf(
            "com.android.systemui",
            "com.android.keyguard",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller"
        )

        private val SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "com.android.launcher",
            "com.android.launcher3",
            "com.google.android.googlequicksearchbox",
            "com.google.android.apps.nexuslauncher",
            "com.android.settings",
            "com.android.keyguard",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.android.shell",
            "com.android.vending",
            "com.samsung.android.app.routines",
            "com.samsung.android.themestore",
            "com.sec.android.app.launcher"
        )
        
        private val INPUT_METHOD_PACKAGES = setOf(
            "com.google.android.inputmethod.latin",
            "com.samsung.android.honeyboard",
            "com.swiftkey.swiftkeyfree",
            "com.touchtype.swiftkey",
            "org.futo.inputmethod.latin"
        )

        fun start(context: Context) = sync(context)

        fun sync(context: Context) {
            val app = context.applicationContext
            onMain { dispatchLifecycle(app, lifecycle.request(required(app))) }
        }

        /** Safe even when Android has accepted a start but has not created the service yet. */
        fun stop(context: Context) {
            val app = context.applicationContext
            onMain { dispatchLifecycle(app, lifecycle.request(false)) }
        }

        private fun required(context: Context): Boolean {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val mode = FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, null))
            return ForegroundDetectionLifecycle.required(ForegroundPrivacyEvents.requested,
                ManualFirewallState.intent(prefs), FirewallUtils.loadFirewallEnabled(prefs),
                mode.requiresForegroundDetection(), FirewallPrivacy.observerRequested(context))
        }

        private fun onMain(action: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post { action() }
        }

        private fun dispatchLifecycle(context: Context, action: ForegroundDetectionLifecycle.Action) {
            when (action) {
                ForegroundDetectionLifecycle.Action.NONE -> Unit
                ForegroundDetectionLifecycle.Action.WAKE -> instance?.synchronizeRequest()
                ForegroundDetectionLifecycle.Action.START -> try {
                    if (context.startForegroundService(Intent(context, ForegroundDetectionService::class.java)) == null)
                        lifecycle.startFailed()
                } catch (failure: RuntimeException) {
                    lifecycle.startFailed()
                    Log.w(TAG, "Failed to start ForegroundDetectionService", failure)
                }
            }
        }
    }

    @Volatile private var currentForegroundPackage: String? = null
    @Volatile private var lastManagedPackage: String? = null
    @Volatile private var isShizuWallFocused: Boolean? = null

    @Volatile private var pendingBlockPackage: String? = null

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Default + serviceJob)
    private val watchOwner = Any()

    private var pollJob: Job? = null
    private var latestStartId = 0
    private var initialized = false
    @Volatile private var foregroundAcknowledged = false
    @Volatile private var eventObserverAttempted = false
    private val reconcile = Channel<Unit>(Channel.CONFLATED)
    private data class Sample(val generation: Long, val key: String)
    private val samples = Channel<Sample>(Channel.CONFLATED)
    private val foregroundStateLock = kotlinx.coroutines.sync.Mutex()
    private val sampleGeneration = java.util.concurrent.atomic.AtomicLong()
    private val sampleSequence = java.util.concurrent.atomic.AtomicLong()
    private val sampleOfferLock = Any()
    private fun offerSample(key: String, generation: Long = sampleGeneration.get(), expectedSequence: Long? = null): Boolean =
        synchronized(sampleOfferLock) {
            if (generation != sampleGeneration.get() || (expectedSequence != null && expectedSequence != sampleSequence.get()))
                return@synchronized false
            sampleSequence.incrementAndGet()
            samples.trySend(Sample(generation, key)).isSuccess
        }
    @Volatile private var lastWatchSampleAt = -1L
    @Volatile private var lastWatchAttemptAt = -1L
    @Volatile private var lastFallbackSampleAt = -1L
    private var lastSmartPolicyRevision = -1L
    @Volatile private var lastRecoveryAt = -1L
    @Volatile private var recoveryRequested = true
    @Volatile private var lastLeaseRenewedAt = -1L
    private val focusRevision = java.util.concurrent.atomic.AtomicLong()
    private var lastFocusRevision = -1L
    private var lastFocusAppliedAt = -1L
    private var lastAppliedFocus: Boolean? = null

    private lateinit var sharedPreferences: SharedPreferences

    @Volatile private var cachedFirewallEnabled = false
    @Volatile private var cachedFirewallMode = FirewallMode.DEFAULT

    @Volatile private var cachedShellExecutor: ShellExecutor? = null
    private val executorLock = Any()

    @Volatile private var dynamicSkipPackages: Set<String> = emptySet()
    @Volatile private var dynamicImePackages: Set<String> = emptySet()
    @Volatile private var selectedPackages: Set<String> = emptySet()
    @Volatile private var cachedAppModes: Map<String, Int> = emptyMap()

    private fun promoteToForeground(): Boolean {
        return try {
            // Acknowledge Android's start before reading policy journals. Every
            // published version has real controls: Android can defer or shed later
            // updates, so the initial notification must already be usable.
            val notification = FirewallNotificationControls.addExplicitStop(this,
                NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.hail_fw_privacy_observer_title))
                .setContentText(getString(R.string.hail_fw_privacy_observer_summary))
                .setSmallIcon(R.drawable.hail_fw_ic_quick_tile)
                .setContentIntent(FirewallNotificationControls.open(this))
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW))
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foregroundAcknowledged = true
            true
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Foreground observer promotion failed", failure)
            false
        }
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (FirewallControlPresentation.changed(key)) updateNotification(lastManagedPackage)
        val controlChanged = FirewallControlRequests.changed(key)
        if (controlChanged || key in setOf(MainActivity.KEY_FIREWALL_ENABLED, ManualFirewallState.KEY_INTENT, MainActivity.KEY_FIREWALL_MODE,
                MainActivity.KEY_WORKING_MODE, MainActivity.KEY_SELECTED_APPS, MainActivity.KEY_APP_MODES)) {
            recoveryRequested = true
            focusRevision.incrementAndGet()
        }
        if (controlChanged) {
            // An On request can finish without changing any policy preference. Its
            // temporary refusal still needs a fresh decision for the same task.
            lastFallbackSampleAt = -1L
            reconcile.trySend(Unit)
        }
        when (key) {
            FirewallPrivacy.KEY_LAUNCH_TOAST, MainActivity.KEY_ACTIVE_PACKAGES, ManualFirewallState.KEY_VERIFIED -> {
                eventObserverAttempted = false
                reconcile.trySend(Unit)
            }
            MainActivity.KEY_FIREWALL_ENABLED, ManualFirewallState.KEY_INTENT -> {
                eventObserverAttempted = false
                cachedFirewallEnabled = ManualFirewallState.intent(prefs) && FirewallUtils.loadFirewallEnabled(prefs)
                reconcile.trySend(Unit)
            }
            MainActivity.KEY_FIREWALL_MODE -> {
                eventObserverAttempted = false
                cachedFirewallMode = FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, null))
                offerSample("")
                reconcile.trySend(Unit)
            }
            MainActivity.KEY_WORKING_MODE -> {
                eventObserverAttempted = false
                synchronized(executorLock) { cachedShellExecutor = null }
                lastWatchSampleAt = -1L
                lastWatchAttemptAt = -1L
                lastFallbackSampleAt = -1L
                sampleGeneration.incrementAndGet()
                offerSample("")
                reconcile.trySend(Unit)
            }
            MainActivity.KEY_SELECTED_APPS -> {
                selectedPackages = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()) ?: emptySet()
                lastWatchSampleAt = -1L
                lastFallbackSampleAt = -1L
                offerSample("")
                reconcile.trySend(Unit)
            }
            MainActivity.KEY_APP_MODES -> {
                cachedAppModes = FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
                lastWatchSampleAt = -1L
                lastFallbackSampleAt = -1L
                offerSample("")
                reconcile.trySend(Unit)
            }
        }
    }

    private suspend fun stopDetection(revision: Long, observerUnavailable: Boolean = false): Boolean = withContext(Dispatchers.Main.immediate) {
        if (instance !== this@ForegroundDetectionService || latestStartId <= 0 || !lifecycle.canStop(revision))
            return@withContext false
        // A worker can sample between a new main-thread request and its wakeup.
        // Recheck the stop reason on that same thread before accepting teardown.
        if (lifecycle.request.wanted && required(this@ForegroundDetectionService)) {
            if (!observerUnavailable || !deviceUnlocked() || !eventObserverAttempted ||
                ForegroundTaskWatcher.isActiveFor(watchOwner) ||
                (cachedFirewallEnabled && cachedFirewallMode.requiresForegroundDetection())) return@withContext false
        }
        // Never demote before Android accepts this startId. A newer queued start
        // still carries a foreground promise and must receive its own acknowledgement.
        if (!lifecycle.stopping(revision, stopSelfResult(latestStartId))) return@withContext false
        foregroundAcknowledged = false
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to stop foreground", e)
        }
        resetForegroundState()
        true
    }

    private fun resetForegroundState() {
        currentForegroundPackage = null
        pendingBlockPackage = null
        isShizuWallFocused = null
        sharedPreferences.edit().putString(MainActivity.KEY_SMART_FOREGROUND_APP, "").apply()
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            if (action == Intent.ACTION_PACKAGE_ADDED || action == Intent.ACTION_PACKAGE_REMOVED) {
                serviceScope.launch(Dispatchers.Default) {
                    dynamicSkipPackages = resolveDynamicSkipPackages()
                    Log.d(TAG, "Skip-packages refreshed (${dynamicSkipPackages.size} pkgs)")
                }
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) offerSample("")
            lastWatchAttemptAt = -1L
            lastFallbackSampleAt = -1L
            eventObserverAttempted = false
            recoveryRequested = true
            reconcile.trySend(Unit)
        }
    }

    private fun deviceUnlocked(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive &&
            !ScreenLockModeReceiver.isDeviceLocked(this)

    override fun onCreate() {
        super.onCreate()
        sharedPreferences = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        instance = this
        createNotificationChannel()
        // Android also rejects a stop before this acknowledgement, not just a slow
        // startup. No observer, backend work, or policy-driven shutdown precedes it.
        // https://developer.android.com/develop/background-work/services/fgs/troubleshooting
        if (promoteToForeground()) {
            cachedFirewallEnabled = ManualFirewallState.intent(sharedPreferences) && FirewallUtils.loadFirewallEnabled(sharedPreferences)
            cachedFirewallMode = FirewallMode.fromName(sharedPreferences.getString(MainActivity.KEY_FIREWALL_MODE, null))
            lifecycle.created(required(this))
            initializeDetection()
        }
    }

    private fun initializeDetection() {
        if (initialized) return
        initialized = true

        val restoredApp = sharedPreferences.getString(MainActivity.KEY_SMART_FOREGROUND_APP, null)
        if (!restoredApp.isNullOrEmpty()) {
            lastManagedPackage = restoredApp
        }

        selectedPackages = sharedPreferences.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()) ?: emptySet()
        cachedAppModes = FirewallTargets.parseAppModes(sharedPreferences.getString(MainActivity.KEY_APP_MODES, "{}"))

        serviceScope.launch(Dispatchers.IO) {
            dynamicSkipPackages = resolveDynamicSkipPackages()
        }

        serviceScope.launch {
            ShizukuUserServiceManager.availability.collect { available ->
                if (!available) ForegroundPrivacyEvents.dispatch(null)
                eventObserverAttempted = false
                lastWatchSampleAt = -1L
                lastFallbackSampleAt = -1L
                if (available) lastWatchAttemptAt = -1L
                recoveryRequested = true
                focusRevision.incrementAndGet()
                reconcile.trySend(Unit)
                if (!available && cachedFirewallEnabled && cachedFirewallMode.requiresForegroundDetection() &&
                    WorkingMode.of(this@ForegroundDetectionService) == WorkingMode.SHIZUKU) {
                    protectionError("The privileged firewall helper is unavailable; the last temporary rule has not been verified.")
                    offerSample("")
                    reconcile.trySend(Unit)
                }
            }
        }

        sharedPreferences.registerOnSharedPreferenceChangeListener(prefListener)

        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packageReceiver, pkgFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)

        serviceScope.launch(Dispatchers.Main.immediate) {
            FirewallOperations.state.collect { updateNotification(lastManagedPackage) }
        }

        Log.d(TAG, "Foreground service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        // onCreate already acknowledged the foreground start. Reposting the
        // startup notification here can replace richer controls that are live.
        if (!foregroundAcknowledged && !promoteToForeground()) {
            if (stopSelfResult(startId)) lifecycle.promotionFailed()
            return START_NOT_STICKY
        }
        lifecycle.created(required(this))
        if (lifecycle.request.wanted && !required(this)) lifecycle.request(false)
        lifecycle.acknowledged()
        initializeDetection()
        synchronizeRequest()
        return if (lifecycle.request.wanted) START_STICKY else START_NOT_STICKY
    }

    /** Main-thread wakeup; an existing service does not need another foreground start request. */
    private fun synchronizeRequest() {
        cachedFirewallEnabled = ManualFirewallState.intent(sharedPreferences) && FirewallUtils.loadFirewallEnabled(sharedPreferences)
        cachedFirewallMode = FirewallMode.fromName(sharedPreferences.getString(MainActivity.KEY_FIREWALL_MODE, null))
        if (!foregroundAcknowledged || lifecycle.phase != ForegroundDetectionLifecycle.Phase.RUNNING) return
        if (!ForegroundTaskWatcher.isActiveFor(watchOwner)) eventObserverAttempted = false
        recoveryRequested = true
        updateNotification(lastManagedPackage)
        startPolling()
        reconcile.trySend(Unit)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        foregroundAcknowledged = false
        sampleGeneration.incrementAndGet()
        ForegroundTaskWatcher.stop(watchOwner)
        FirewallPrivacy.onForegroundTask(this, null)
        ForegroundPrivacyEvents.dispatch(null)
        sharedPreferences.unregisterOnSharedPreferenceChangeListener(prefListener)
        try { unregisterReceiver(packageReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        serviceScope.cancel()
        // An orderly service stop restores immediately. Abrupt app death is
        // bounded by the privileged helper's independently expiring leases.
        CoroutineScope(Dispatchers.IO).launch { foregroundStateLock.withLock { revokeTemporaryAccess() } }
        Log.d(TAG, "Service destroyed")
        super.onDestroy()
        if (instance === this) {
            instance = null
            dispatchLifecycle(applicationContext, lifecycle.destroyed())
        }
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = serviceScope.launch {
            revokeTemporaryAccess()
            val consumer = launch {
                for (sample in samples) {
                    try {
                        foregroundStateLock.withLock {
                            if (sample.generation == sampleGeneration.get() && lifecycle.request.wanted) {
                                if (cachedFirewallEnabled && cachedFirewallMode.requiresForegroundDetection()) onForegroundSample(sample.key)
                                PrivacyEnforcementCoordinator.invalidateEvidence()
                                ForegroundPrivacyEvents.dispatch(sample.key.takeIf { deviceUnlocked() })
                                FirewallPrivacy.onForegroundTask(this@ForegroundDetectionService,
                                    sample.key.takeIf { deviceUnlocked() })
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Foreground sample handling failed", e)
                        if (cachedFirewallMode.requiresForegroundDetection()) {
                            protectionError(e.message ?: "Foreground access could not be verified")
                            foregroundStateLock.withLock { revokeTemporaryAccess() }
                        }
                    }
                }
            }
            try {
                while (isActive) {
                    val request = lifecycle.request
                    val enforceForeground = request.wanted && cachedFirewallEnabled && cachedFirewallMode.requiresForegroundDetection()
                    val observeEvents = request.wanted && (ForegroundPrivacyEvents.requested || FirewallPrivacy.observerRequested(this@ForegroundDetectionService))
                    if (!enforceForeground && !observeEvents) {
                        foregroundStateLock.withLock { revokeTemporaryAccess() }
                        if (stopDetection(request.revision)) return@launch
                        continue
                    }
                    if (!enforceForeground) {
                        // Reuse this service and its single task-stack subscription. Toast-only
                        // mode does no heartbeat, task polling or routine firewall writes.
                        if (!deviceUnlocked()) {
                            foregroundStateLock.withLock {
                                sampleGeneration.incrementAndGet()
                                ForegroundTaskWatcher.stop(watchOwner)
                                FirewallPrivacy.onForegroundTask(this@ForegroundDetectionService, null)
                                ForegroundPrivacyEvents.dispatch(null)
                                eventObserverAttempted = false
                            }
                        } else if (!eventObserverAttempted ||
                            (ForegroundTaskWatcher.isActiveFor(watchOwner) && !ForegroundTaskWatcher.observationOnly)) {
                            eventObserverAttempted = true
                            try {
                                foregroundStateLock.withLock {
                                    val generation = sampleGeneration.incrementAndGet()
                                    ForegroundTaskWatcher.stop(watchOwner)
                                    // Finish any pre-existing smart-mode lease before changing roles.
                                    revokeTemporaryAccess()
                                    ForegroundTaskWatcher.start(applicationContext, watchOwner, observeOnly = true,
                                        reason = ForegroundTaskWatcher.StartReason.OBSERVE_EVENTS) {
                                        if (sampleGeneration.get() == generation) {
                                            offerSample(it, generation)
                                            reconcile.trySend(Unit)
                                        }
                                    }
                                }
                            } catch (cancelled: CancellationException) { throw cancelled
                            } catch (_: Exception) {
                                ForegroundTaskWatcher.stop(watchOwner)
                                FirewallPrivacy.onForegroundTask(this@ForegroundDetectionService, null)
                                ForegroundPrivacyEvents.dispatch(null)
                                Log.w(TAG, "Launch observer is unavailable; existing firewall policy is unchanged")
                            }
                        }
                        if (deviceUnlocked() && eventObserverAttempted && !ForegroundTaskWatcher.isActiveFor(watchOwner)) {
                            // Do not retain an idle foreground service when observation failed,
                            // including an asynchronous registration/stream failure. A backend
                            // or host UI event can request a new service; no retry timer is added.
                            // Power saving is the exception. It checks focus by itself and must outlive a
                            // Shizuku outage to restore its settings: once this service ends, Android can
                            // freeze Hail and refuse a new start until the user opens it.
                            if (ForegroundPrivacyEvents.powerRequested) {
                                if (withTimeoutOrNull(POWER_OBSERVER_RETRY_MS) { reconcile.receive() } == null)
                                    eventObserverAttempted = false
                                continue
                            }
                            if (stopDetection(request.revision, observerUnavailable = true)) return@launch
                            continue
                        }
                        // An active observer waits only for task, connection and screen events.
                        reconcile.receive()
                        continue
                    }
                    eventObserverAttempted = false
                    try {
                        if (!deviceUnlocked()) {
                            // Screen-off access is restored once; an idle locked device
                            // does not need foreground queries or chain polling.
                            foregroundStateLock.withLock {
                                sampleGeneration.incrementAndGet()
                                ForegroundTaskWatcher.stop(watchOwner)
                                lastWatchSampleAt = -1L
                                revokeTemporaryAccess()
                            }
                            val pending = sharedPreferences.getStringSet(KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty().isNotEmpty()
                            if (pending || lastManagedPackage != null) {
                                withTimeoutOrNull(RECONCILE_INTERVAL_MS) { reconcile.receive() }
                            } else reconcile.receive()
                            continue
                        }
                        val working = WorkingMode.fromName(sharedPreferences.getString(MainActivity.KEY_WORKING_MODE, null))
                        val watchInvalid = !ForegroundTaskWatcher.isActiveFor(watchOwner) ||
                            ForegroundTaskWatcher.mode != working || ForegroundTaskWatcher.observationOnly ||
                            ForegroundTaskWatcher.isStale()
                        val watchNow = SystemClock.elapsedRealtime()
                        if (watchInvalid && ForegroundMonitorPolicy.watchRestartDue(lastWatchAttemptAt, watchNow)) {
                            val restartReason = when {
                                ForegroundTaskWatcher.isStale() -> ForegroundTaskWatcher.StartReason.STALE_SUBSCRIPTION
                                ForegroundTaskWatcher.isActiveFor(watchOwner) -> ForegroundTaskWatcher.StartReason.MODE_CHANGED
                                else -> ForegroundTaskWatcher.StartReason.DISCONNECTED
                            }
                            lastWatchAttemptAt = watchNow
                            // A fallback task query cannot keep a dead subscription alive.
                            // Revoke outstanding exceptions before replacing stale evidence.
                            foregroundStateLock.withLock {
                                val generation = sampleGeneration.incrementAndGet()
                                ForegroundTaskWatcher.stop(watchOwner)
                                revokeTemporaryAccess()
                                lastWatchSampleAt = -1L
                                lastFallbackSampleAt = -1L
                                ForegroundTaskWatcher.start(applicationContext, watchOwner, reason = restartReason) {
                                    if (sampleGeneration.get() == generation) {
                                        lastWatchSampleAt = SystemClock.elapsedRealtime()
                                        offerSample(it, generation)
                                        reconcile.trySend(Unit)
                                    }
                                }
                            }
                            recoveryRequested = true
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (recoveryRequested || lastRecoveryAt < 0 || now - lastRecoveryAt >= ForegroundMonitorPolicy.RECOVERY_MS) {
                            recoveryRequested = false
                            // Use the same state lock and live policy as explicit controls.
                            // A delayed watcher iteration cannot re-enable a chain after Off.
                            recoverForegroundChain()
                            lastRecoveryAt = SystemClock.elapsedRealtime()
                        }
                        val watcherHealthy = ForegroundTaskWatcher.isActiveFor(watchOwner) &&
                            ForegroundTaskWatcher.mode == working && !ForegroundTaskWatcher.observationOnly &&
                            !ForegroundTaskWatcher.isStale()
                        val lastEvidenceAt = if (watcherHealthy) maxOf(lastWatchSampleAt, lastFallbackSampleAt)
                            else lastFallbackSampleAt
                        if (ForegroundMonitorPolicy.taskProbeDue(watcherHealthy, lastEvidenceAt, now)) {
                            val generation = sampleGeneration.get()
                            val sequence = sampleSequence.get()
                            val observation = ForegroundTaskProbe.observe(applicationContext)
                            val key = (observation as? ForegroundTaskProbe.Observation.Focused)?.key.orEmpty()
                            // A newer callback that arrived while this query ran wins. Do not
                            // overwrite it with a stale fallback result or stale error.
                            if (offerSample(key, generation, sequence) && observation == ForegroundTaskProbe.Observation.Unavailable) {
                                protectionError("The foreground app could not be verified; temporary access is being restored to blocked.")
                            }
                            if (generation == sampleGeneration.get()) {
                                lastFallbackSampleAt = SystemClock.elapsedRealtime()
                                ForegroundTaskWatcher.recordFallback(watchOwner, lastFallbackSampleAt,
                                    observation != ForegroundTaskProbe.Observation.Unavailable)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Reconcile iteration failed", e)
                        recoveryRequested = true
                        protectionError(e.message ?: "Foreground firewall recovery is pending")
                        offerSample("")
                    }
                    val wait = if (recoveryRequested) RECONCILE_INTERVAL_MS else
                        ForegroundMonitorPolicy.nextDelay(maxOf(lastWatchSampleAt, lastFallbackSampleAt), lastRecoveryAt, SystemClock.elapsedRealtime())
                    val usingFallback = !ForegroundTaskWatcher.isActiveFor(watchOwner) ||
                        ForegroundTaskWatcher.isStale() || ForegroundTaskWatcher.observationOnly ||
                        ForegroundTaskWatcher.mode != WorkingMode.of(this@ForegroundDetectionService)
                    withTimeoutOrNull(if (usingFallback) minOf(wait, ForegroundMonitorPolicy.FALLBACK_PROBE_MS) else wait) { reconcile.receive() }
                }
            } finally {
                consumer.cancel()
                samples.close()
                ForegroundTaskWatcher.stop(watchOwner)
            }
        }
    }

    private suspend fun recoverForegroundChain() {
        whileIn(FirewallMode.entries.filter { it.requiresForegroundDetection() }.toSet(), Unit) {
            if (FirewallControlRequests.pending(sharedPreferences) != null) return@whileIn
            when (ForegroundPolicy.chainAction(true, PerUidFirewall.chainEnabled(this))) {
                ForegroundPolicy.ChainAction.KEEP, ForegroundPolicy.ChainAction.SKIP -> Unit
                ForegroundPolicy.ChainAction.UNVERIFIED ->
                    throw IllegalStateException("Foreground chain could not be read [UID_CHAIN_READBACK]")
                ForegroundPolicy.ChainAction.RESTORE -> {
                    val outcome = PerUidFirewall.setChainEnabledOutcome(this, true)
                    check(outcome.success) { outcome.error.ifBlank { "Foreground chain recovery failed [UID_CHAIN_READBACK]" } }
                }
            }
        }
    }

    private suspend fun onForegroundSample(packageName: String) {
        if (packageName.isBlank() || !deviceUnlocked()) {
            revokeTemporaryAccess()
            return
        }
        if (isTransientOverlayPackage(packageName)) {
            revokeTemporaryAccess()
            return
        }
        if (deferForegroundForPendingControl()) return

        if (cachedFirewallMode == FirewallMode.FOCUS_TRACKER) {
            processFocusTracker(packageName)
            return
        }

        if (!ForegroundPolicy.needsPolicyReevaluation(currentForegroundPackage, packageName,
                lastSmartPolicyRevision, focusRevision.get())) {
            if (lastManagedPackage != null && lastManagedPackage != packageName) {
                revokeTemporaryAccess()
                processPackageChange(packageName)
                return
            }
            healBlockedForegroundApp(packageName)
            return
        }

        // A queued watch sample can already be stale after rapid task switches.
        // Read the current task instead of waiting 350 ms and dropping both tasks
        // when the two samples differ. The privileged write still confirms focus
        // immediately before and after granting its bounded lease.
        val confirm = ForegroundTaskProbe.query(applicationContext)
        if (confirm.isNullOrBlank() || !deviceUnlocked() || isTransientOverlayPackage(confirm)) {
            revokeTemporaryAccess()
            return
        }
        if (!ForegroundPolicy.needsPolicyReevaluation(currentForegroundPackage, confirm,
                lastSmartPolicyRevision, focusRevision.get())) healBlockedForegroundApp(confirm)
        else processPackageChange(confirm)
    }

    private suspend fun healBlockedForegroundApp(packageName: String) {
        if (!cachedFirewallEnabled) return
        if (packageName != lastManagedPackage) return
        val now = SystemClock.elapsedRealtime()
        if (lastLeaseRenewedAt >= 0 && now >= lastLeaseRenewedAt && now - lastLeaseRenewedAt < 2_000L) return
        if (!PerUidFirewall.canTemporarilyAllow(this, packageName)) { revokeTemporaryAccess(); return }
        var failure = "The foreground exception could not be renewed; its rule requires verification."
        val renewed = whileIn(SMART_MODES, false) {
            try {
                if (!deviceUnlocked()) return@whileIn false
                // setForegroundRules verifies expectedTask in the privileged helper
                // before and after the write; no duplicate app-side query is needed.
                recordTemporary(listOf(packageName))
                val result = PerUidFirewall.setForegroundRules(this, listOf(packageName to PerUidFirewall.RULE_DEFAULT), packageName).single()
                if (result.success) {
                    lastLeaseRenewedAt = SystemClock.elapsedRealtime()
                    val blocked = sharedPreferences.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet()).orEmpty()
                    sharedPreferences.edit()
                        .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, blocked - packageName)
                        .putString(MainActivity.KEY_SMART_FOREGROUND_APP, packageName)
                        .apply()
                } else failure = result.error
                result.success
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Foreground exception renewal failed")
                failure = e.message ?: failure
                false
            }
        }
        if (renewed) protectionError("")
        else { protectionError(failure); revokeTemporaryAccess() }
    }

    private suspend fun processFocusTracker(newPackage: String) {
        currentForegroundPackage = newPackage
        val focused = AppKey.packageOf(newPackage) == this.packageName && deviceUnlocked()
        val revision = focusRevision.get()
        if (!ForegroundMonitorPolicy.needsFocusUpdate(focused, lastAppliedFocus, revision == lastFocusRevision,
                lastFocusAppliedAt, SystemClock.elapsedRealtime())) return
        isShizuWallFocused = focused
        try {
            val applied = whileIn(setOf(FirewallMode.FOCUS_TRACKER), false) {
                // An allow still verifies the expected task in the privileged helper.
                applyFocusTrackerRules(getShellExecutor(), focused)
            }
            if (applied) {
                lastAppliedFocus = focused
                lastFocusRevision = revision
                lastFocusAppliedAt = SystemClock.elapsedRealtime()
            }
            if (!applied && temporaryKeys().isNotEmpty()) revokeTemporaryAccess()
            Log.d(TAG, "ShizuWall Focused: $focused")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Focus Tracker rule update failed", e)
            protectionError(e.message ?: "Focus Tracker recovery is pending")
            revokeTemporaryAccess()
        }
    }

    private suspend fun processPackageChange(newPackage: String) {
        if (cachedFirewallMode !in SMART_MODES || !cachedFirewallEnabled) return
        if (deferForegroundForPendingControl()) return
        val revision = focusRevision.get()
        if (!ForegroundPolicy.needsPolicyReevaluation(currentForegroundPackage, newPackage,
                lastSmartPolicyRevision, revision)) return

        val isPlatformSkip = shouldAlwaysSkipPackage(newPackage)
        val shouldManage = !isPlatformSkip && PerUidFirewall.canTemporarilyAllow(this, newPackage)
        // Eligibility can suspend for a profile lookup. Never settle a transient
        // control refusal, including a request that completed during that lookup.
        if (deferForegroundForPendingControl()) return
        if (revision != focusRevision.get()) {
            revokeTemporaryAccess()
            currentForegroundPackage = null
            return
        }
        lastSmartPolicyRevision = revision

        if (!shouldManage) {
            // Restore all outstanding temporary rules, not merely the last remembered
            // app. A failed allow can leave debt without setting lastManagedPackage.
            if (lastManagedPackage != null || temporaryKeys().isNotEmpty()) revokeTemporaryAccess()
            val settled = lastManagedPackage == null && temporaryKeys().isEmpty()
            currentForegroundPackage = newPackage.takeIf { settled }
            if (settled && PerUidFirewall.chainEnabled(this) == true) protectionError("")

            return
        }

        if (newPackage == pendingBlockPackage) {
            pendingBlockPackage = null
        }

        val previous = lastManagedPackage
        currentForegroundPackage = newPackage
        lastManagedPackage = newPackage

        handleForegroundAppChange(previous, newPackage)
    }

    private suspend fun deferForegroundForPendingControl(): Boolean {
        if (FirewallControlRequests.pending(sharedPreferences) == null) return false
        revokeTemporaryAccess()
        currentForegroundPackage = null
        lastSmartPolicyRevision = -1L
        return true
    }

    private fun isPackageSelected(key: String): Boolean {
        if (selectedPackages.contains(key)) return true
        if (AppKey.isSecondary(key) && !MultiUserApps.isEnabled(this)) {
            return selectedPackages.contains(AppKey.packageOf(key))
        }
        return false
    }

    private fun shouldAlwaysSkipPackage(key: String): Boolean {
        val packageName = AppKey.packageOf(key)
        if (packageName == this.packageName) return true
        if (SYSTEM_PACKAGES.contains(packageName)) return true
        if (INPUT_METHOD_PACKAGES.contains(packageName)) return true
        if (dynamicSkipPackages.contains(packageName)) return true

        // Package-name substrings do not establish a launcher, IME or protected UID.
        // Keep actual platform/role exclusions; the UID policy also rejects system UIDs.
        return false
    }

    private fun resolveDynamicSkipPackages(): Set<String> {
        val packages = mutableSetOf<String>()
        try {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME) }
            for (info in packageManager.queryIntentActivities(homeIntent, PackageManager.MATCH_ALL)) {
                packages.add(info.activityInfo.packageName)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve launchers", e)
        }
        val imePackages = mutableSetOf<String>()
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.forEach { imePackages.add(it.packageName) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve input methods", e)
        }
        dynamicImePackages = imePackages
        packages.addAll(imePackages)
        return packages
    }

    private fun isTransientOverlayPackage(key: String): Boolean {
        val packageName = AppKey.packageOf(key)
        if (OVERLAY_PACKAGES.contains(packageName)) return true
        if (INPUT_METHOD_PACKAGES.contains(packageName)) return true
        if (dynamicImePackages.contains(packageName)) return true
        return false
    }

    private suspend fun handleForegroundAppChange(previousPackage: String?, newPackage: String) {
        val success = updateFirewallRules(previousPackage, newPackage)

        if (success) {
            lastLeaseRenewedAt = SystemClock.elapsedRealtime()
            protectionError("")
            sharedPreferences.edit()
                .putString(MainActivity.KEY_SMART_FOREGROUND_APP, newPackage)
                .apply()

            updateNotification(newPackage)
        } else {
            // The previous deny may already have succeeded and the new allow may
            // have lost its reply. Never infer either outcome from the old task.
            revokeTemporaryAccess()
        }
    }

    private suspend fun <T> whileIn(modes: Set<FirewallMode>, fallback: T, block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            FirewallUtils.stateLock.withLock {
                val live = ManualFirewallState.intent(sharedPreferences) && FirewallUtils.loadFirewallEnabled(sharedPreferences) &&
                    FirewallUtils.firewallMode(sharedPreferences) in modes
                if (live) block() else fallback
            }
        }

    private suspend fun blockPackage(packageName: String): Boolean =
        whileIn(FirewallMode.entries.toSet(), false) {
            try {
                val group = PerUidFirewall.foregroundGroup(this, packageName).ifEmpty { listOf(packageName) }
                val block = shouldRestoreDeny(group)
                val claims = manualClaims(group)
                beginDynamicChange(claims, block)
                val result = execWithRetry(getShellExecutor(), FirewallCommands.networking(packageName, !block))
                finishDynamicChange(claims.toList(), block, claims.map { result })
                if (!result.success) {
                    Log.w(TAG, "Foreground rule restoration failed")
                    protectionError(result.stderr.ifBlank { "Temporary access restoration is pending for $packageName" })
                    return@whileIn false
                }

                saveRestoredTemporary(packageName, group, block)

                withContext(Dispatchers.Main) { updateNotification(null) }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Foreground rule restoration failed")
                protectionError(e.message ?: "Temporary access restoration is pending for $packageName")
                false
            }
        }

    private suspend fun revokeTemporaryAccess() {
        lastAppliedFocus = null
        if (!ManualFirewallState.intent(sharedPreferences) || !FirewallUtils.loadFirewallEnabled(sharedPreferences)) return
        val pending = sharedPreferences.getStringSet(KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty().toMutableSet()
        lastManagedPackage?.let(pending::add)
        sharedPreferences.getString(MainActivity.KEY_SMART_FOREGROUND_APP, null)?.takeIf { it.isNotBlank() }?.let(pending::add)
        for (key in pending) {
            if (blockPackage(key) && lastManagedPackage == key) lastManagedPackage = null
        }
        currentForegroundPackage = null
    }

    private fun temporaryKeys(): Set<String> =
        sharedPreferences.getStringSet(KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty().toSet()

    /** Persist completion before another UID can receive an exception. Caller holds stateLock. */
    private fun saveRestoredTemporary(key: String, group: Collection<String>, block: Boolean) {
        val active = sharedPreferences.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet()).orEmpty().toMutableSet()
        if (block) active.addAll(group.filter { isPackageSelected(it) }.ifEmpty { listOf(key) })
        else active.removeAll(group.toSet())
        check(sharedPreferences.edit()
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, active)
            .putStringSet(KEY_TEMPORARY_PACKAGES, temporaryKeys() - key)
            .apply {
                if (sharedPreferences.getString(MainActivity.KEY_SMART_FOREGROUND_APP, null) == key)
                    putString(MainActivity.KEY_SMART_FOREGROUND_APP, "")
            }.commit()) { "Could not persist restored foreground rule [POLICY_STORE_FAILED]" }
    }

    private suspend fun recordTemporary(keys: Collection<String>) {
        check(FirewallControlRequests.pending(sharedPreferences) == null) {
            "An explicit firewall control must finish before temporary access [UID_RULE_UNCERTAIN]"
        }
        check(ForegroundPolicy.mayGrantWithPending(temporaryKeys(), keys.toSet())) {
            "An earlier foreground exception requires verified restoration [UID_RULE_UNCERTAIN]"
        }
        val aliases = keys.flatMap { PerUidFirewall.foregroundGroup(this, it).ifEmpty { listOf(it) } }.toSet()
        check(aliases.intersect(ManualFirewallState.pendingScopes(sharedPreferences)).isEmpty()) {
            "A scope transition must finish before temporary access [UID_RULE_UNCERTAIN]"
        }
        // A lease may have been applied even if its reply is lost. Do not keep showing
        // an old active deny while that outcome is uncertain; recovery tracks the lease.
        check(sharedPreferences.edit().putStringSet(KEY_TEMPORARY_PACKAGES,
            sharedPreferences.getStringSet(KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty() + keys)
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES,
                sharedPreferences.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet()).orEmpty() - aliases).commit()) {
            "Could not record temporary firewall access"
        }
    }

    private fun shouldRestoreDeny(group: Collection<String>): Boolean {
        val mode = FirewallUtils.firewallMode(sharedPreferences)
        val liveModes = FirewallTargets.parseAppModes(sharedPreferences.getString(MainActivity.KEY_APP_MODES, "{}"))
        val freezeOwners = com.aistra.hail.firewall.utils.FreezeFirewall.owners(sharedPreferences)
        val privacyOwners = PrivacyEnforcementCoordinator.trackedLockdownKeys(this)
        return group.any { it in freezeOwners || it in privacyOwners } || group.any { key ->
            val policyKey = if (MultiUserApps.isEnabled(this)) key else AppKey.packageOf(key)
            FirewallTargets.shouldBlockOnToggle(mode, isPackageSelected(key), liveModes[policyKey] ?: 0,
                ScreenLockModeReceiver.isDeviceLocked(this))
        }
    }

    private fun manualClaims(group: Collection<String>): Set<String> {
        val known = ManualFirewallState.requestedKeys(sharedPreferences) + ManualFirewallState.verifiedKeys(sharedPreferences) +
            ManualFirewallState.pendingBlocks(sharedPreferences) + ManualFirewallState.pendingAllows(sharedPreferences)
        return group.filterTo(linkedSetOf()) { isPackageSelected(it) || it in known }
    }

    private fun beginDynamicChange(keys: Set<String>, block: Boolean) {
        if (keys.isEmpty()) return
        ManualFirewallState.recordBoot(this, sharedPreferences)
        ManualFirewallState.recordDynamicRequest(sharedPreferences, if (block) keys else emptySet(), if (block) emptySet() else keys)
    }

    private fun finishDynamicChange(keys: List<String>, block: Boolean, results: List<com.aistra.hail.firewall.shell.ShellResult>) {
        if (keys.isEmpty()) return
        val verified = keys.filterIndexed { index, _ -> results.getOrNull(index)?.isEffectivelySuccess == true }.toSet()
        val errors = keys.mapIndexedNotNull { index, key ->
            val result = results.getOrNull(index)
            if (key in verified) null else key to (result?.let { it.stderr.ifBlank { it.stdout }.takeIf(String::isNotBlank) }
                ?: "Dynamic rule readback unavailable [UID_READBACK_UNAVAILABLE]")
        }.toMap()
        ManualFirewallState.recordDynamicResults(sharedPreferences,
            if (block) keys.toSet() else emptySet(), if (block) emptySet() else keys.toSet(),
            if (block) verified else emptySet(), if (block) emptySet() else verified, errors)
        if (errors.isNotEmpty()) FirewallReconciler.request(this)
    }

    private suspend fun applyFocusTrackerRules(executor: ShellExecutor, isFocused: Boolean): Boolean {
        val pkgs = selectedPackages.toList()
        val shouldEnableNetworking = isFocused

        val protected = com.aistra.hail.firewall.utils.FreezeFirewall.protectedKeys(this, sharedPreferences)
        val targets = pkgs.filterNot { it == packageName || ShizukuPackageResolver.isShizukuPackage(this, it) || it in protected }
        val results: List<com.aistra.hail.firewall.shell.ShellResult>
        if (targets.isNotEmpty()) {
            if (!shouldEnableNetworking) beginDynamicChange(targets.toSet(), true)
            results = if (shouldEnableNetworking) {
                recordTemporary(targets)
                PerUidFirewall.setForegroundRules(this, targets.map { it to PerUidFirewall.RULE_DEFAULT }, currentForegroundPackage)
                    .map { com.aistra.hail.firewall.shell.ShellResult(if (it.success) 0 else 1, "", it.error) }
            } else executor.execBatch(FirewallCommands.blockAll(targets))
        } else results = emptyList()
        if (!shouldEnableNetworking) finishDynamicChange(targets, true, results)

        val activePkgs = sharedPreferences.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet()).orEmpty().toMutableSet()
        targets.forEachIndexed { index, key ->
            if (results[index].success) { if (isFocused) activePkgs.remove(key) else activePkgs.add(key) }
            else Log.w(TAG, "Focus tracker rule update failed")
        }
        if (results.all { it.success }) protectionError("")
        else protectionError(results.first { !it.success }.stderr.ifBlank { "Focus Tracker rules could not be verified" })
        sharedPreferences.edit()
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, activePkgs)
            .apply {
                if (!isFocused) putStringSet(KEY_TEMPORARY_PACKAGES,
                    sharedPreferences.getStringSet(KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty() -
                        targets.filterIndexed { index, _ -> results[index].success }.toSet())
            }
            .apply()

        withContext(Dispatchers.Main) { updateNotification(null) }
        return results.all { it.success }
    }

    private fun getShellExecutor(): ShellExecutor {
        cachedShellExecutor?.let { return it }
        synchronized(executorLock) {
            cachedShellExecutor?.let { return it }
            return ShellExecutorProvider.forContext(this).also { cachedShellExecutor = it }
        }
    }

    private suspend fun execWithRetry(executor: ShellExecutor, command: String): com.aistra.hail.firewall.shell.ShellResult {
        val first = executor.exec(command)
        if (first.success) return first
        delay(RETRY_DELAY_MS)
        return executor.exec(command)
    }

    private suspend fun cleanupStaleBlockedPackages() {
        val blocked = sharedPreferences.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet()) ?: emptySet()
        if (blocked.isEmpty()) return

        val protected = com.aistra.hail.firewall.utils.FreezeFirewall.protectedKeys(this, sharedPreferences)
        val stale = blocked.filter { !selectedPackages.contains(it) && it !in protected }.toSet()
        if (stale.isEmpty()) return

        try {
            val executor = getShellExecutor()
            val remaining = blocked.toMutableSet()
            var pending = stale.toList()
            repeat(2) { attempt ->
                if (pending.isEmpty()) return@repeat
                if (attempt > 0) delay(RETRY_DELAY_MS)
                val results = executor.execBatch(
                    FirewallCommands.unblockAll(pending)
                )
                val failed = mutableListOf<String>()
                pending.forEachIndexed { index, pkg ->
                    val result = results[index]
                    if (result.isEffectivelySuccess) {
                        remaining.remove(pkg)
                    } else {
                        failed.add(pkg)
                        if (attempt > 0) {
                            val err = result.stderr.ifEmpty { result.stdout }
                            Log.w(TAG, "Stale firewall rule cleanup failed")
                        }
                    }
                }
                pending = failed
            }
            sharedPreferences.edit()
                .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, remaining)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed stale-block cleanup", e)
        }
    }

    private suspend fun updateFirewallRules(previousPackage: String?, newPackage: String): Boolean {
        return whileIn(SMART_MODES, false) {
            try {
                val executor = getShellExecutor()
                val shouldBlockPrevious = !previousPackage.isNullOrEmpty() && previousPackage != newPackage
                val blockResult = if (shouldBlockPrevious) {
                    val group = PerUidFirewall.foregroundGroup(this, checkNotNull(previousPackage)).ifEmpty { listOf(checkNotNull(previousPackage)) }
                    val block = shouldRestoreDeny(group)
                    val claims = manualClaims(group)
                    beginDynamicChange(claims, block)
                    execWithRetry(executor, FirewallCommands.networking(previousPackage, !block)).also { result ->
                        finishDynamicChange(claims.toList(), block, claims.map { result })
                        if (result.success) saveRestoredTemporary(previousPackage, group, block)
                    }
                } else {
                    null
                }
                val blockOk = blockResult?.success ?: true

                if (!blockOk) {
                    val blockErr = blockResult?.stderr?.ifEmpty { blockResult.stdout } ?: ""
                    Log.w(TAG, "Previous foreground exception restoration failed")
                    protectionError(blockErr.ifBlank { "Previous foreground exception restoration is pending" })
                    return@whileIn false // Never open a second UID while the old exception remains uncertain.
                }

                val confirmed = ForegroundTaskProbe.query(applicationContext)
                if (ForegroundPolicy.confirmed(newPackage, confirmed, deviceUnlocked()) == null ||
                    !PerUidFirewall.canTemporarilyAllow(this, newPackage)) return@whileIn false
                recordTemporary(listOf(newPackage))
                val allowResult = PerUidFirewall.setForegroundRules(this,
                    listOf(newPackage to PerUidFirewall.RULE_DEFAULT), newPackage).single()
                val allowOk = allowResult.success
                if (!allowOk) {
                    Log.w(TAG, "Foreground exception could not be allowed")
                    protectionError(allowResult.error)
                    return@whileIn false
                }

                val currentActive = sharedPreferences.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet())?.toMutableSet() ?: mutableSetOf()
                if (blockOk && shouldBlockPrevious) {
                    val group = PerUidFirewall.foregroundGroup(this, checkNotNull(previousPackage)).ifEmpty { listOf(checkNotNull(previousPackage)) }
                    if (shouldRestoreDeny(group)) currentActive.addAll(manualClaims(group))
                    else currentActive.removeAll(group.toSet())
                }
                if (allowOk) {
                    currentActive.removeAll(PerUidFirewall.foregroundGroup(this, newPackage).toSet())
                }

                sharedPreferences.edit()
                    .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, currentActive)
                    .putStringSet(KEY_TEMPORARY_PACKAGES,
                        sharedPreferences.getStringSet(KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty() -
                            if (shouldBlockPrevious) setOf(previousPackage!!) else emptySet())
                    .apply()

                allowOk && blockOk
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error updating firewall rules", e)
                protectionError(e.message ?: "Foreground firewall rules could not be verified")
                false
            }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.hail_fw_smart_foreground_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.hail_fw_smart_foreground_notification_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(activePackage: String?): Notification {
        val state = FirewallControlPresentation.state(this, sharedPreferences)
        // Notification listeners should not receive the identity of the foreground app.
        val observerOnly = !(cachedFirewallEnabled && cachedFirewallMode.requiresForegroundDetection())
        val contentText = if (observerOnly) getString(R.string.hail_fw_privacy_observer_summary)
            else FirewallControlPresentation.title(this, state)

        val error = if (!observerOnly && sharedPreferences.getString(KEY_PROTECTION_ERROR, "").orEmpty().isNotEmpty())
            getString(R.string.hail_fw_foreground_protection_interrupted) else ""
        val title = when {
            observerOnly -> R.string.hail_fw_privacy_observer_title
            error.isNotEmpty() -> R.string.hail_fw_foreground_protection_interrupted
            cachedFirewallMode == FirewallMode.FOCUS_TRACKER ->
                if (isShizuWallFocused == true) R.string.hail_fw_focus_tracker_paused else R.string.hail_fw_focus_tracker_active
            else -> R.string.hail_fw_smart_foreground_active
        }
        val body = listOf(error.ifEmpty { contentText }, FirewallControlPresentation.detail(this, state))
            .filter(String::isNotBlank).joinToString(" · ")
        return FirewallNotificationControls.add(this, sharedPreferences, NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(title))
            .setContentText(body)
            .setSubText(FirewallControlPresentation.title(this, state))
            .setSmallIcon(R.drawable.hail_fw_ic_quick_tile)
            .setContentIntent(FirewallNotificationControls.open(this))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW))
            .build()
    }

    private fun updateNotification(activePackage: String?) {
        if (!foregroundAcknowledged) return
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(activePackage))
        } catch (_: Exception) {}
    }

    private fun protectionError(message: String) {
        if (sharedPreferences.getString(KEY_PROTECTION_ERROR, "").orEmpty() == message) return
        sharedPreferences.edit().putString(KEY_PROTECTION_ERROR, message)
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis()).apply()
        updateNotification(lastManagedPackage)
    }
}
