package com.aistra.hail.privacy

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.preference.PreferenceManager
import com.aistra.hail.HailApp
import com.aistra.hail.firewall.privacy.ForegroundPrivacyEvents
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

data class PrivacyAutomationSettings(val refreezeOnLeave: Boolean = false, val delaySeconds: Int = 10,
                                     val lockdownOnScreenOff: Boolean = false)
data class PrivacyAutomationSnapshot(val lockdownRequested: Boolean = false, val lockdownApplied: Int = 0,
    val pending: Int = 0, val busy: Boolean = false, val message: String? = null, val refreezeObserverActive: Boolean = false)

/** App-owned automation; shares the existing foreground observer and freeze engine. */
object PrivacyRuntime {
    private const val LEAVE = PrivacyAutomationPolicy.REFREEZE_ON_LEAVE
    private const val DELAY = PrivacyAutomationPolicy.REFREEZE_DELAY
    private const val SCREEN_OFF = PrivacyAutomationPolicy.LOCKDOWN_ON_SCREEN_OFF
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(PrivacyAutomationSnapshot())
    val state = mutableState.asStateFlow()
    private var initialized = false
    private var background: BackgroundIsolationController? = null
    private data class Command(val enabled: Boolean, val version: Long)
    private val commands = Channel<Command>(Channel.CONFLATED)
    private val recoveries = Channel<Unit>(Channel.CONFLATED)
    private val operationLock = Mutex()
    private val commandVersion = AtomicLong()
    private val stateVersion = AtomicLong()
    @Volatile private var operationActive = false
    private var lastRequested: Boolean? = null
    private var screenOffJob: Job? = null
    private var evidenceExpiry: Job? = null
    private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)

    fun settings(context: Context): PrivacyAutomationSettings {
        val prefs = prefs(context)
        return PrivacyAutomationSettings(prefs.getBoolean(LEAVE, false),
            PrivacyAutomationPolicy.boundedDelay(prefs.getInt(DELAY, 10)), prefs.getBoolean(SCREEN_OFF, false))
    }
    fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext
        background = BackgroundIsolationController(app, scope)
        scope.launch {
            for (command in commands) perform(app, requestVersion = command.version) {
                if (command.enabled) PrivacyLockdownController.activate(app) else PrivacyLockdownController.release(app)
            }
        }
        scope.launch {
            for (ignored in recoveries) {
                delay(250)
                perform(app, showBusy = false) {
                    val version = commandVersion.get()
                    var result = PrivacyLockdownController.recover(app)
                    for (backoff in listOf(500L, 2_000L)) {
                        if (result.pending == 0 || commandVersion.get() != version) break
                        delay(backoff)
                        if (commandVersion.get() != version) break
                        result = PrivacyLockdownController.recover(app)
                    }
                    result
                }
            }
        }
        syncObserver(app)
        refreshState(app)
        requestRecovery(app)
    }
    private suspend fun perform(context: Context, showBusy: Boolean = true, requestVersion: Long? = null,
                                action: suspend () -> PrivacyLockdownResult) {
        operationLock.withLock {
            if (requestVersion != null && requestVersion != commandVersion.get()) return@withLock
            val version = requestVersion ?: commandVersion.get()
            stateVersion.incrementAndGet()
            operationActive = true
            var interrupted = false
            if (showBusy) mutableState.update { it.copy(busy = true, message = null) }
            try {
                val result = action()
                val observed = PrivacyLockdownController.currentEvidence(context)
                mutableState.update { it.copy(lockdownRequested = result.requested, lockdownApplied = observed.verified,
                    pending = observed.pending, message = observed.message) }
                if (version == commandVersion.get()) lastRequested = result.requested
                evidenceExpiry?.cancel()
                if (observed.requested && observed.verified > 0) evidenceExpiry = scope.launch {
                    delay(PrivacyLockdownController.EVIDENCE_TTL_MS + 1)
                    refreshState(context)
                }
            } catch (cancelled: CancellationException) {
                interrupted = true
                PrivacyLockdownController.invalidateEvidence()
                mutableState.update { it.copy(lockdownApplied = 0,
                    message = "Privacy protection was interrupted. Its saved recovery state is retained.") }
                throw cancelled
            }
            catch (_: Exception) {
                PrivacyLockdownController.invalidateEvidence()
                val record = withContext(Dispatchers.IO) { runCatching { PrivacyLockdownStore.read(context) }.getOrNull() }
                val networkDebt = if (Build.VERSION.SDK_INT >= 30)
                    runCatching { PrivacyEnforcementCoordinator.trackedLockdownKeys(context).size }.getOrDefault(0) else 0
                mutableState.update { it.copy(lockdownRequested = record?.requested ?: it.lockdownRequested,
                    lockdownApplied = 0,
                    pending = maxOf(networkDebt, record?.let { saved -> if (saved.requested) (saved.targets - saved.overrides).size
                        else saved.releaseRecovery.size } ?: it.pending),
                    message = "Privacy protection could not be completed. Its saved recovery state is retained.") }
                if (record != null && version == commandVersion.get()) lastRequested = record.requested
            } finally {
                operationActive = false
                stateVersion.incrementAndGet()
                if (showBusy) mutableState.update { it.copy(busy = false) }
                if (interrupted) refreshState(context)
                refreshSurfaces(context)
            }
        }
    }
    fun setRefreezeOnLeave(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(LEAVE, enabled).apply()
        scope.launch { if (!enabled) background?.cancelAll(); syncObserver(context); refreshState(context) }
    }
    fun setRefreezeDelay(context: Context, seconds: Int) {
        prefs(context).edit().putInt(DELAY, PrivacyAutomationPolicy.boundedDelay(seconds)).apply()
        scope.launch { background?.cancelAll() }
    }
    fun setLockdownOnScreenOff(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(SCREEN_OFF, enabled).apply()
        scope.launch {
            if (!enabled) screenOffJob?.cancel()
            syncObserver(context)
            HailApp.app.setAutoFreezeService()
            refreshState(context)
        }
    }
    private fun syncObserver(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val options = settings(context)
        if (!options.refreezeOnLeave && !options.lockdownOnScreenOff) background?.resetObservation()
        ForegroundPrivacyEvents.setConsumer(context, options.refreezeOnLeave || options.lockdownOnScreenOff) { key ->
            scope.launch {
                background?.observe(key)
                mutableState.update { it.copy(refreezeObserverActive = ForegroundPrivacyEvents.observerActive) }
            }
        }
    }
    fun requestToggleLockdown(context: Context) {
        val requested = lastRequested ?: state.value.lockdownRequested
        if (requested) requestReleaseLockdown(context) else requestActivateLockdown(context)
    }
    suspend fun toggleLockdown(context: Context) {
        val app = context.applicationContext
        initialize(app)
        val version = commandVersion.incrementAndGet()
        // A tile or widget Activity can be recreated while Android is changing an app.
        // Only its waiter should be cancelled. Finish the operation under the application lock.
        scope.launch {
            perform(app, requestVersion = version) {
                val enabled = withContext(Dispatchers.IO) { !PrivacyLockdownStore.read(app).requested }
                if (enabled) PrivacyLockdownController.activate(app) else PrivacyLockdownController.release(app)
            }
        }.join()
    }
    /** Application-owned completion; a screen may stop waiting without cancelling protection work. */
    fun requestLockdownChange(context: Context, enabled: Boolean): Job {
        val app = context.applicationContext
        initialize(app)
        lastRequested = enabled
        val version = commandVersion.incrementAndGet()
        return scope.launch {
            perform(app, requestVersion = version) {
                if (enabled) PrivacyLockdownController.activate(app) else PrivacyLockdownController.release(app)
            }
        }
    }
    fun requestActivateLockdown(context: Context) {
        initialize(context); lastRequested = true; commands.trySend(Command(true, commandVersion.incrementAndGet()))
    }
    fun requestReleaseLockdown(context: Context) {
        initialize(context); lastRequested = false; commands.trySend(Command(false, commandVersion.incrementAndGet()))
    }
    fun requestRecovery(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        if (!initialized) { initialize(context); return }
        if (PrivacyLockdownStore.hasRecord(context) || PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isNotEmpty())
            recoveries.trySend(Unit)
        syncObserver(context)
        if (settings(context).lockdownOnScreenOff) HailApp.app.setAutoFreezeService()
    }
    /** Explicit user actions take precedence over later lockdown release or delayed refreeze. */
    fun onFreezeRequest(context: Context, packages: Set<String>, source: String) {
        if (source == PrivacyLockdownController.SOURCE || source == "privacy_refreeze" || source == "auto_freeze") return
        // Corruption disables journal recovery as well; it must not disable ordinary explicit actions.
        if (PrivacyLockdownStore.hasRecord(context)) {
            if (runCatching { PrivacyLockdownStore.manualChange(context, packages) }.getOrDefault(false)) onBackendUnavailable(context)
        }
        if (prefs(context).getBoolean(LEAVE, false)) scope.launch { packages.forEach { background?.cancelPackage(it) } }
    }
    fun onPackageChanged(context: Context, packageName: String, removed: Boolean) {
        if (!prefs(context).getBoolean(LEAVE, false) && !PrivacyLockdownStore.hasRecord(context)) return
        scope.launch {
            background?.cancelPackage(packageName)
            val targeted = runCatching { packageName in PrivacyLockdownStore.read(context).targets }.getOrDefault(false)
            if (targeted) onBackendUnavailable(context)
            if (removed && targeted) withContext(Dispatchers.IO) {
                PrivacyLockdownStore.update(context) { it.forget(setOf(packageName)) }
            }
            if (targeted) requestRecovery(context)
        }
    }
    fun onScreenChanged(context: Context, screenOff: Boolean) {
        scope.launch {
            screenOffJob?.cancel()
            if (!screenOff) return@launch
            background?.cancelAll()
            if (!settings(context).lockdownOnScreenOff) return@launch
            val version = commandVersion.get()
            screenOffJob = scope.launch screenOffAction@{
                delay(250)
                if (context.getSystemService(PowerManager::class.java)?.isInteractive != false ||
                    !settings(context).lockdownOnScreenOff) return@screenOffAction
                val foreground = background?.screenOffForeground()
                if (foreground == null) {
                    mutableState.update { it.copy(message = "Screen-off lockdown was skipped because the foreground app could not be verified.") }
                    return@screenOffAction
                }
                // An explicit Off after this screen event takes precedence over its delayed action.
                perform(context, requestVersion = version) { PrivacyLockdownController.activate(context, foreground) }
            }
        }
    }
    fun refreshState(context: Context) {
        scope.launch(Dispatchers.IO) {
            try {
                val version = stateVersion.get()
                val record = PrivacyLockdownStore.read(context)
                val evidence = PrivacyLockdownController.currentEvidence(context)
                mutableState.update { previous ->
                    if (operationActive || version != stateVersion.get()) previous.copy(refreezeObserverActive = Build.VERSION.SDK_INT >= 30 && ForegroundPrivacyEvents.observerActive)
                    else previous.copy(lockdownRequested = record.requested,
                        lockdownApplied = if (evidence.requested == record.requested) evidence.verified else 0,
                        pending = if (evidence.requested == record.requested) evidence.pending else record.targets.size,
                        message = evidence.message ?: previous.message,
                        refreezeObserverActive = Build.VERSION.SDK_INT >= 30 && ForegroundPrivacyEvents.observerActive)
                }
                if (lastRequested == null) lastRequested = record.requested
                refreshSurfaces(context, requestTile = false)
            } catch (_: Exception) {
                mutableState.update { it.copy(message = "The lockdown recovery record could not be read. No new app changes were made.") }
            }
        }
    }
    fun onSettingsRestored(context: Context) {
        HailPrivacySettings.applyRecentsPrivacy(context)
        scope.launch {
            background?.resetObservation()
            screenOffJob?.cancel()
            syncObserver(context)
            HailApp.app.setAutoFreezeService()
            refreshState(context)
        }
    }
    fun onBackendUnavailable(context: Context) {
        if (!PrivacyLockdownStore.hasRecord(context) && !prefs(context).getBoolean(LEAVE, false)) return
        stateVersion.incrementAndGet()
        PrivacyLockdownController.invalidateEvidence()
        mutableState.update { it.copy(lockdownApplied = 0, refreezeObserverActive = false) }
        refreshSurfaces(context)
    }
    private fun refreshSurfaces(context: Context, requestTile: Boolean = true) {
        runCatching { PrivacyLockdownWidget.refresh(context) }.onFailure(com.aistra.hail.utils.HLog::e)
        if (requestTile && Build.VERSION.SDK_INT >= 24) runCatching {
            android.service.quicksettings.TileService.requestListeningState(context,
                android.content.ComponentName(context, PrivacyLockdownTileService::class.java))
        }.onFailure(com.aistra.hail.utils.HLog::e)
    }
}
