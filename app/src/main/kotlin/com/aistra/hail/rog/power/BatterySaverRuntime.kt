package com.aistra.hail.rog.power

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.util.concurrent.atomic.AtomicReference
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.aistra.hail.R
import com.aistra.hail.firewall.privacy.ForegroundPrivacyEvents
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.rog.RogDevice
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One application-owned coordinator. Task observation shares the firewall service. */
internal object BatterySaverRuntime {
    data class Snapshot(val apps: List<ManagedApp> = emptyList(), val global: Boolean = false,
        val display: DisplaySaving = DisplaySaving.EXTREME, val foreground: String? = null,
        val message: String = "Battery Saver inactive", val pending: Int = 0, val observerRequested: Boolean = false,
        val followAndroid: Boolean = true, val androidSaver: Boolean? = null,
        val ultraConfirmed: Boolean = false, val powerRequested: Boolean = false,
        val backgroundPending: Int = 0, val followingAndroid: Boolean = false,
        val lastAppResult: String? = null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val focusWake = Channel<Unit>(Channel.CONFLATED)
    private val backgroundWake = Channel<Unit>(Channel.CONFLATED)
    private val backgroundLock = Mutex()
    private val restrictions = BackgroundRestrictions()
    private val launchHint = AtomicReference<String?>()
    private val focus = PowerFocusTracker()
    private val tasks = Channel<Unit>(Channel.CONFLATED)

    private fun interactiveUnlocked(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun offerTask(key: String?) {
        focus.update(key)
        tasks.trySend(Unit)
    }
    private val mutable = MutableStateFlow(Snapshot())
    val state = mutable.asStateFlow()
    private var initialized = false
    private var foreground: String? = null
    private var generation = 0L
    private var processedFocusEpoch = 0L
    private var observing = false
    /** True while Hail changes device-wide power settings. Per-app background checks wait for it. */
    private val changingPower = MutableStateFlow(false)
    private var helperMisses = 0
    private var detectionNote: String? = null
    /** Shown with the policy status, because without focus evidence no app can start it. */
    @Volatile private var detectionFailed = false
    private var lastObserverRetry = 0L
    val supported: Boolean get() = RogDevice.isAsus && Build.VERSION.SDK_INT >= 30
    private var notificationsFor: String? = null
    private var notificationSynced = false
    private var wasActive = false
    @Synchronized fun initialize(context: Context) {
        if (initialized || !supported) return
        initialized = true
        val app = context.applicationContext
        // Publish saved marks before any Shizuku work, including after process recreation.
        runCatching {
            val store = BatterySaverStore(app)
            mutable.value = Snapshot(apps = store.apps(), global = store.global, display = store.display,
                followAndroid = store.followAndroid)
        }
        val screenEvents = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> offerTask(null)
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> wake.trySend(Unit)
                    Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> {
                        UnifiedPowerEngine.powerSourceChanged()
                        wake.trySend(Unit)
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        wake.trySend(Unit)
                        focusWake.trySend(Unit)
                    }
                }
            }
        }
        ContextCompat.registerReceiver(app, screenEvents, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        if (RogDevice.isAsus) {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { wake.trySend(Unit) }
            }
            runCatching {
                app.contentResolver.registerContentObserver(Settings.Global.getUriFor(AsusModeController.GLOBAL), false, observer)
                app.contentResolver.registerContentObserver(Settings.System.getUriFor(AsusModeController.SYSTEM), false, observer)
                app.contentResolver.registerContentObserver(Settings.Global.getUriFor("asus_gamemode"), false, observer)
            }
        }
        scope.launch {
            for (task in tasks) {
                lock.withLock {
                    try { onTask(app, focus.snapshot()) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { reportFailure(error) }
                }
            }
        }
        scope.launch {
            for (signal in backgroundWake) {
                try { syncBackground(app) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { lock.withLock { reportFailure(error) } }
            }
        }
        scope.launch {
            val schedule = PowerProbeSchedule()
            while (isActive) {
                val watch = state.value.apps.any { it.enabled }
                if (!watch || !interactiveUnlocked(app) || !RogPowerControls.available) {
                    if (focus.snapshot().key != null) offerTask(null)
                    focusWake.receive()
                    continue
                }
                launchHint.getAndSet(null)?.let(schedule::launch)
                val revision = focus.snapshot().revision
                val session = ShizukuConnection.state.value
                val observation = observeFocus(app)
                if (session != ShizukuConnection.state.value || !interactiveUnlocked(app)) continue
                val key = (observation as? ForegroundTaskProbe.Observation.Focused)?.key
                val failed = observation == ForegroundTaskProbe.Observation.Unavailable
                val accepted = if (failed) focus.unavailable(revision) else focus.updateIfCurrent(revision, key)
                if (accepted) tasks.trySend(Unit)
                val idle = if (ForegroundPrivacyEvents.observerActive || helperMisses > 0) 5_000L else 2_000L
                withTimeoutOrNull(schedule.nextDelay(key, failed, idle)) { focusWake.receive() }
            }
        }
        scope.launch {
            ShizukuConnection.state.collect {
                if (!it.ready) offerTask(null)
                wake.trySend(Unit)
                focusWake.trySend(Unit)
            }
        }
        scope.launch {
            while (isActive) {
                lock.withLock { safelyReconcile(app) }
                // No polling while there is no policy or recovery debt.
                val native = UnifiedPowerEngine.nativeQualified(app)
                val busy = runCatching { val s = BatterySaverStore(app)
                    native || s.global || s.followAndroid || s.apps().isNotEmpty() || UnifiedPowerEngine.hasPending(app) }.getOrDefault(true)
                // A partial OEM transition must be retried promptly even when
                // ASUS does not emit a settings-change notification.
                val delay = runCatching { UnifiedPowerEngine.recheckDelay(app) }.getOrDefault(10_000L)
                if (busy) withTimeoutOrNull(delay) { wake.receive() } else wake.receive()
            }
        }
    }

    /**
     * The shared helper also carries firewall rules, which can make it unavailable during recovery.
     * Battery Saver must not depend on that, so ask through Hail's own command after three misses.
     */
    private suspend fun observeFocus(context: Context): ForegroundTaskProbe.Observation {
        val shared = ForegroundTaskProbe.observeShizuku(context)
        if (shared != ForegroundTaskProbe.Observation.Unavailable) {
            helperMisses = 0
            detectionStatus(context, failed = false, "Open app detected through the firewall helper")
            return shared
        }
        if (++helperMisses < 3) return shared
        val own = try { ForegroundTaskProbe.classify(RogPowerControls.foregroundTask()) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { shared }
        val failed = own == ForegroundTaskProbe.Observation.Unavailable
        detectionStatus(context, failed, if (failed) "Open app cannot be detected"
            else "Firewall helper unavailable; open app detected with a separate command")
        return own
    }

    private fun detectionStatus(context: Context, failed: Boolean, note: String) {
        if (detectionNote != note) {
            detectionNote = note
            AsusModeTrace.record(context, note)
        }
        if (detectionFailed != failed) {
            detectionFailed = failed
            wake.trySend(Unit)
        }
    }

    /** WorkManager waits here too, without holding up foreground detection or device recovery. */
    private suspend fun syncBackground(app: Context) = backgroundLock.withLock {
        val snapshot = state.value
        val result = restrictions.sync(app, snapshot.apps, snapshot.foreground,
            turn = { changingPower.first { !it } }) { item ->
            val current = state.value.apps
            current === snapshot.apps || item in current
        }
        lock.withLock {
            val store = BatterySaverStore(app)
            val saved = store.apps()
            val updated = saved.mapNotNull { item ->
                if (item in result.changes) result.changes[item] else item
            }
            // Apply only exact matches, never overwrite a newer selection or pause.
            if (updated != saved) {
                store.save(updated)
                refresh()
            }
            mutable.value = mutable.value.copy(apps = updated, backgroundPending = result.pending)
        }
    }

    /** Called under lock. Missing focus releases foreground-owned settings. */
    private suspend fun onTask(context: Context, observed: PowerFocusTracker.Snapshot) {
        val key = observed.key
        val interactive = interactiveUnlocked(context)
        val pkg = key?.takeIf { interactive }?.takeUnless { AppKey.isSecondary(it) }?.let(AppKey::packageOf)
            ?.takeIf { it.isNotEmpty() && RogPowerControls.packageName(it) }
        val focusEpoch = observed.epoch
        if (pkg != foreground || focusEpoch != processedFocusEpoch) {
            val store = BatterySaverStore(context)
            val saved = store.apps()
            val managed = saved.filter { it.enabled }.map { it.pkg }.toSet()
            foreground?.takeIf { it in managed }?.let { AsusModeTrace.record(context, "Left managed app $it") }
            pkg?.takeIf { it in managed }?.let { AsusModeTrace.record(context, "Entered managed app $it") }
            val now = System.currentTimeMillis()
            val updated = saved.map {
                it.copy(exemptUntil = BatteryExemptionPolicy.onFocusChange(it.exemptUntil, now,
                    leaving = it.pkg == foreground, entering = it.pkg == pkg))
            }
            if (updated != saved) store.save(updated)
            processedFocusEpoch = focusEpoch
            foreground = pkg
            generation++
            safelyReconcile(context)
        }
    }

    /** A dispatched launch never grants a policy. It only wakes the independent focus probe. */
    fun onLaunch(pkg: String) {
        val saved = state.value
        if (saved.apps.none { it.enabled && (it.pkg == pkg || it.pkg == saved.foreground) }) return
        launchHint.set(pkg)
        focusWake.trySend(Unit)
    }

    fun refresh() { wake.trySend(Unit); focusWake.trySend(Unit) }

    /** Invoked by durable work after a process restart or delayed exemption expiry. */
    suspend fun recover(context: Context) = withContext(Dispatchers.IO) {
        if (!RogDevice.isAsus || Build.VERSION.SDK_INT < 30) return@withContext
        initialize(context)
        lock.withLock { reconcile(context.applicationContext, enqueueBackground = false) }
        syncBackground(context.applicationContext)
    }

    private fun syncObserver(context: Context, wanted: Boolean) {
        if (observing == wanted) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (wanted && !ForegroundPrivacyEvents.observerActive && now - lastObserverRetry >= 60_000) {
                lastObserverRetry = now
                com.aistra.hail.firewall.services.ForegroundDetectionService.sync(context)
            }
            return
        }
        observing = wanted
        ForegroundPrivacyEvents.setPowerConsumer(context, if (wanted) { key ->
            if (key.isNullOrEmpty() && RogPowerControls.available && interactiveUnlocked(context)) {
                // The shared service sends blanks for both transport errors and empty tasks.
                // Immediately check real focus. Reject any probe from before this event.
                focus.invalidateProbe()
                focusWake.trySend(Unit)
            } else offerTask(key?.takeIf { it.isNotEmpty() && RogPowerControls.available })
        } else null)
        if (!wanted) { focus.update(null); foreground = null; generation++ }
    }

    @Suppress("DEPRECATION")
    fun eligible(context: Context, info: ApplicationInfo): Boolean {
        val pkg = info.packageName
        val pm = context.packageManager
        val launcher = pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        val ime = android.provider.Settings.Secure.getString(context.contentResolver,
            android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        return supported && RogPowerControls.eligible(context, info) && pkg != launcher && pkg != ime &&
            pkg !in setOf("moe.shizuku.privileged.api", "com.android.emergency", "com.android.server.telecom")
    }

    @Suppress("DEPRECATION")
    internal fun resolve(context: Context, pkg: String): ManagedApp? = try {
        val info = context.packageManager.getPackageInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS or
            PackageManager.MATCH_UNINSTALLED_PACKAGES)
        info.applicationInfo?.takeIf {
            it.flags and ApplicationInfo.FLAG_INSTALLED != 0 && eligible(context, it)
        }?.let { ManagedApp(pkg, it.uid, info.firstInstallTime, owned = true) }
    } catch (_: PackageManager.NameNotFoundException) { null }
    catch (_: RuntimeException) { null }

    private fun matches(context: Context, app: ManagedApp): Boolean =
        resolve(context, app.pkg)?.sameInstall(app) == true

    /** Persist once, then let the application scope apply or restore settings after the UI closes. */
    suspend fun selectMany(context: Context, packages: Collection<String>, enabled: Boolean): SelectionResult =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            check(supported) { "Battery Saver requires an ASUS device running Android 11 or newer" }
            initialize(app)
            lock.withLock {
                val store = BatterySaverStore(app)
                val edit = BatterySelection.edit(store.apps(), packages, enabled) { resolve(app, it) }
                if (edit.result.changed > 0) {
                    store.save(edit.apps)
                    mutable.value = mutable.value.copy(apps = edit.apps)
                    generation++
                    syncObserver(app, store.global || edit.apps.any { it.enabled })
                    refresh()
                }
                edit.result
            }
        }

    suspend fun configure(context: Context, global: Boolean? = null, display: DisplaySaving? = null, followAndroid: Boolean? = null) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                check(supported) { "Unified battery management requires Android 11 or newer" }
                val store = BatterySaverStore(context)
                if (global != null) store.global = global
                if (display != null) store.display = display
                if (followAndroid != null) store.followAndroid = followAndroid
                generation++
                reconcile(context.applicationContext)
            }
        }

    suspend fun exempt(context: Context, pkg: String, pause: Boolean, requestedAt: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        lock.withLock {
            val store = BatterySaverStore(context)
            store.save(store.apps().map {
                if (it.pkg == pkg && it.enabled && matches(context, it))
                    it.copy(exemptUntil = if (pause) BatteryExemptionPolicy.deadline(requestedAt) else 0)
                else it
            })
            generation++
            reconcile(context.applicationContext, enqueueBackground = false)
        }
        syncBackground(context.applicationContext)
    }

    private suspend fun safelyReconcile(context: Context) {
        try { reconcile(context) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { reportFailure(error) }
    }

    private fun reportFailure(error: Exception) {
        mutable.value = mutable.value.copy(ultraConfirmed = false,
            message = "Power recovery pending: ${error.message ?: "unavailable"}")
    }

    private suspend fun reconcile(context: Context, enqueueBackground: Boolean = true) {
        val store = BatterySaverStore(context)
        val now = System.currentTimeMillis()
        val messages = mutableListOf<String>()
        val saved = store.apps()
        val initialExpiry = saved.filter { it.enabled && it.pkg != foreground && it.exemptUntil > now }
            .minOfOrNull { it.exemptUntil }
        try {
            BatteryRecoveryWork.sync(context, UnifiedPowerEngine.nativeQualified(context) || store.global || store.followAndroid || saved.isNotEmpty() || UnifiedPowerEngine.hasPending(context),
                initialExpiry, now)
        } catch (error: Exception) {
            messages += "Recovery scheduling unavailable: ${error.message}"
        }
        val updated = saved.map { item ->
            val until = BatteryExemptionPolicy.bounded(item.exemptUntil, now)
            val paused = BatteryExemptionPolicy.active(until, now, foreground == item.pkg)
            item.copy(exemptUntil = if (paused) until else 0)
        }
        if (updated != saved) store.save(updated)
        val wanted = store.global || updated.any { it.enabled }
        val expiry = updated.filter { it.enabled && it.pkg != foreground && it.exemptUntil > now }
            .minOfOrNull { it.exemptUntil }
        // Schedule before touching device-wide settings so a crash leaves a recovery path.
        syncObserver(context, wanted)
        val screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive == true
        val marked = updated.firstOrNull { it.enabled && it.pkg == foreground }
        val selected = marked?.takeIf { matches(context, it) }
        if (marked != null && selected == null) messages += "Foreground app identity unavailable or changed"
        val exempt = selected?.let { BatteryExemptionPolicy.active(it.exemptUntil, now, true) } == true
        val androidSaver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode
        // A Hail-owned Android saver lease must never keep the policy alive after its trigger ends.
        val androidOwned = PowerOwnershipJournal(context).read().any { it.key == "android_saver" }
        val following = PowerOwnership.followExternal(store.followAndroid, androidSaver, androidOwned)
        val active = PowerOwnership.foregroundTarget(store.global || following, selected != null, exempt, foreground != null)
        // Following Android has no foreground event to start a new attempt. Without this, one refusal
        // or manual change kept Ultra Durable off the next time Android saving was turned on.
        if (active && !wasActive) generation++
        wasActive = active
        val expected = selected?.pkg
        val focusEpoch = processedFocusEpoch
        val always = (store.global || following) && !(selected != null && exempt)
        // Focus callbacks update independently of the reconciliation lock. A slow ASUS
        // transition must stop as soon as the selected app leaves the foreground.
        val stillActive = {
            (always && (store.global || context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true)) ||
                (expected != null && !exempt && interactiveUnlocked(context) &&
                focus.snapshot().let { it.epoch == focusEpoch &&
                    it.key?.takeUnless { key -> AppKey.isSecondary(key) }?.let(AppKey::packageOf) == expected })
        }
        val applying = mutable.value
        mutable.value = applying.copy(apps = updated, foreground = foreground, observerRequested = wanted,
            powerRequested = active, followingAndroid = following,
            ultraConfirmed = active && applying.foreground == foreground && applying.ultraConfirmed)
        // A notification from an earlier process stays visible, so the first pass always checks it.
        if (!notificationSynced || notificationsFor != selected?.pkg) {
            notificationSynced = true
            notificationsFor = selected?.pkg
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(8043)
                if (selected != null) showNotification(context, selected.pkg, exempt, "Checking power settings…")
            }.onFailure { messages += "Battery notification unavailable" }
        }
        changingPower.value = true
        val result = try {
            UnifiedPowerEngine.reconcile(context, active, screenOn, store.display,
                acquire = RogPowerControls.available, generation = generation, stillActive = stillActive) {
                if (!mutable.value.ultraConfirmed) {
                    mutable.value = mutable.value.copy(ultraConfirmed = true)
                    if (selected != null) runCatching {
                        showNotification(context, selected.pkg, exempt, "Ultra Durable selectors confirmed")
                    }
                }
            }
        } finally { changingPower.value = false }
        messages += result.messages
        try {
            BatteryRecoveryWork.sync(context, UnifiedPowerEngine.nativeQualified(context) || store.followAndroid || wanted || updated.isNotEmpty() || result.pending > 0, expiry, now)
        } catch (error: Exception) {
            messages += "Recovery scheduling unavailable: ${error.message}"
        }
        if (result.pending > 0 && !RogPowerControls.available) messages += "Reconnect Shizuku to restore saved settings"
        val notify = selected?.pkg
        val confirmed = active && result.ultraConfirmed && stillActive()
        val androidOn = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode
        val outcome = when {
            marked == null -> null
            selected == null -> "App identity unavailable or changed"
            exempt -> "Battery Saver temporarily paused"
            !RogPowerControls.available -> "Connect Shizuku to apply Battery Saver"
            result.xOverride -> "Manual X Mode took priority"
            confirmed -> "Ultra Durable selectors confirmed"
            !stillActive() -> "App left before confirmation"
            !RogPowerControls.nativeProfileAvailable -> "Ultra Durable unavailable on this firmware"
            !UnifiedPowerEngine.nativeAutomatic(context) -> "Automatic ASUS mode disabled"
            androidOn == true -> "Android Battery Saver on · Ultra Durable unconfirmed"
            else -> "Ultra Durable unconfirmed · check ASUS power status"
        }
        if (notify != null && outcome != null && (exempt || stillActive()))
            runCatching { showNotification(context, notify, exempt, outcome) }
                .onFailure { messages += "Battery notification unavailable" }
        if (wanted && !RogPowerControls.available) messages += "Connect Shizuku to apply saved Battery Saver settings"
        else if (wanted && detectionFailed) messages += "Hail cannot see which app is open, so marked apps cannot start Battery Saver. Restart Shizuku, then reopen Hail"
        else if (wanted && !ForegroundPrivacyEvents.observerActive) messages += "Using Shizuku foreground checks"
        if (selected != null && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            messages += "Notification permission required for the pause action"
        val status = messages.joinToString("\n").ifEmpty { if (active) "Power policy requested" else "Battery Saver inactive" }
        mutable.value = Snapshot(updated, store.global, store.display, foreground, status, result.pending, wanted,
            store.followAndroid, androidOn, confirmed, active, mutable.value.backgroundPending, following, outcome ?: mutable.value.lastAppResult)
        if (enqueueBackground && (updated.isNotEmpty() || mutable.value.backgroundPending > 0)) backgroundWake.trySend(Unit)
    }

    private fun showNotification(context: Context, pkg: String, exempt: Boolean, status: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(NotificationChannel("hail_app_power", "App battery management", NotificationManager.IMPORTANCE_LOW))
        val label = runCatching { context.packageManager.getApplicationLabel(
            context.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        val intent = Intent(context, BatterySaverActionReceiver::class.java)
            .setAction(if (exempt) BatterySaverActionReceiver.RESUME else BatterySaverActionReceiver.PAUSE)
            .setData(android.net.Uri.parse("hail-power:" + android.net.Uri.encode(pkg)))
            .putExtra("package", pkg)
        val action = PendingIntent.getBroadcast(context, 8043, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, "hail_app_power")
            .setSmallIcon(R.drawable.ic_round_frozen).setContentTitle(label)
            .setContentText(status)
            .setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, if (exempt) "Resume Battery Saver" else "Temporarily disable Battery Saver", action).build()
        runCatching { manager.notify(8043, notification) }
    }
}

class BatterySaverActionReceiver : BroadcastReceiver() {
    companion object {
        const val PAUSE = "com.aistra.hail.power.PAUSE"
        const val RESUME = "com.aistra.hail.power.RESUME"
    }
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.getStringExtra("package") ?: return
        if (intent.action != PAUSE && intent.action != RESUME) return
        val pending = goAsync()
        val app = context.applicationContext
        val pause = intent.action == PAUSE
        val requestedAt = System.currentTimeMillis()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                BatteryRecoveryWork.enqueueAction(app, pkg, pause, requestedAt)
            } catch (_: Exception) {
                // The next foreground visit can still manage the policy.
            } finally { pending.finish() }
        }
    }
}

