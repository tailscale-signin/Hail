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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One application-owned coordinator. Task observation shares the firewall service. */
internal object BatterySaverRuntime {
    data class Snapshot(val apps: List<ManagedApp> = emptyList(), val global: Boolean = false,
        val display: DisplaySaving = DisplaySaving.EXTREME, val foreground: String? = null,
        val message: String = "Battery Saver inactive", val pending: Int = 0, val observerRequested: Boolean = false,
        val followAndroid: Boolean = true, val androidSaver: Boolean? = null,
        val ultraConfirmed: Boolean = false, val powerRequested: Boolean = false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val focusWake = Channel<Unit>(Channel.CONFLATED)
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
    private var lastObserverRetry = 0L
    val supported: Boolean get() = RogDevice.isAsus && Build.VERSION.SDK_INT >= 30
    private var notificationsFor: String? = null
    private data class Verification(val app: ManagedApp, val paused: Boolean, val session: Long, val at: Long)
    private val verified = mutableMapOf<String, Verification>()

    @Synchronized fun initialize(context: Context) {
        if (initialized || !supported) return
        initialized = true
        val app = context.applicationContext
        val screenEvents = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> offerTask(null)
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> wake.trySend(Unit)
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
                    onTask(app, focus.snapshot().key)
                }
            }
        }
        scope.launch {
            while (isActive) {
                // A task callback can be missed after startup, process recreation or a
                // subscription failure. Independently confirm focus while apps are managed.
                val epoch = focus.snapshot().revision
                val watch = runCatching { BatterySaverStore(app).apps().any { it.enabled } }.getOrDefault(false)
                val interactive = interactiveUnlocked(app)
                if (!watch || !interactive || !RogPowerControls.available) {
                    if (watch && !RogPowerControls.available) offerTask(null)
                    focusWake.receive()
                    continue
                }
                val key = ForegroundTaskProbe.queryShizuku(app)
                // Do not let a slow probe overwrite a newer task event.
                if (focus.updateIfCurrent(epoch, key)) tasks.trySend(Unit)
                delay(5_000)
            }
        }
        scope.launch {
            ShizukuConnection.state.collect {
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
                val recovering = runCatching { UnifiedPowerEngine.hasPending(app) }.getOrDefault(true)
                if (busy) withTimeoutOrNull(if (recovering) 10_000L else 60_000L) { wake.receive() } else wake.receive()
            }
        }
    }

    /** Called under lock. Missing focus releases foreground-owned settings. */
    private suspend fun onTask(context: Context, key: String?) {
        val interactive = interactiveUnlocked(context)
        val pkg = key?.takeIf { interactive }?.takeUnless { AppKey.isSecondary(it) }?.let(AppKey::packageOf)
            ?.takeIf { it.isNotEmpty() && RogPowerControls.packageName(it) }
        val focusEpoch = focus.snapshot().epoch
        if (pkg != foreground || focusEpoch != processedFocusEpoch) {
            processedFocusEpoch = focusEpoch
            val store = BatterySaverStore(context)
            val managed = store.apps().filter { it.enabled }.map { it.pkg }.toSet()
            foreground?.takeIf { it in managed }?.let { AsusModeTrace.record(context, "Left managed app $it") }
            pkg?.takeIf { it in managed }?.let { AsusModeTrace.record(context, "Entered managed app $it") }
            val now = System.currentTimeMillis()
            store.save(store.apps().map {
                if (it.exemptUntil > 0 && (it.pkg == foreground || it.pkg == pkg))
                    it.copy(exemptUntil = BatteryExemptionPolicy.deadline(now)) else it
            })
            foreground = pkg
            generation++
            safelyReconcile(context)
        }
    }

    fun refresh() { wake.trySend(Unit); focusWake.trySend(Unit) }

    /** Invoked by durable work after a process restart or delayed exemption expiry. */
    suspend fun recover(context: Context) = withContext(Dispatchers.IO) {
        if (!RogDevice.isAsus || Build.VERSION.SDK_INT < 30) return@withContext
        initialize(context)
        lock.withLock { reconcile(context.applicationContext) }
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
        ForegroundPrivacyEvents.setPowerConsumer(context, if (wanted) { key -> offerTask(key) } else null)
        if (!wanted) { focus.update(null); foreground = null; generation++ }
    }

    @Suppress("DEPRECATION")
    private fun identity(context: Context, pkg: String): ApplicationInfo? = runCatching {
        context.packageManager.getApplicationInfo(pkg, 0)
    }.getOrNull()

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

    private fun matches(context: Context, app: ManagedApp): Boolean {
        val info = identity(context, app.pkg) ?: return false
        @Suppress("DEPRECATION")
        val installed = runCatching { context.packageManager.getPackageInfo(app.pkg, 0).firstInstallTime }.getOrNull()
        return info.uid == app.uid && installed == app.installed && eligible(context, info)
    }

    /** User actions are serialized with recovery and persisted before privileged writes. */
    suspend fun select(context: Context, pkg: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(supported) { "Unified battery management requires Android 11 or newer" }
            val store = BatterySaverStore(context)
            val apps = store.apps().toMutableList()
            val old = apps.indexOfFirst { it.pkg == pkg }
            if (enabled && old < 0) {
                val info = requireNotNull(identity(context, pkg))
                check(eligible(context, info)) { "This app is excluded from automatic power management" }
                val mode = requireNotNull(RogPowerControls.restrictionMode(pkg)) { "Background policy unavailable" }
                check(mode in setOf("allow", "default", "ignore")) { "Existing policy cannot be safely changed" }
                @Suppress("DEPRECATION")
                val installed = context.packageManager.getPackageInfo(pkg, 0).firstInstallTime
                apps += ManagedApp(pkg, info.uid, installed, owned = mode != "ignore")
            } else if (old >= 0) {
                // A disabled record may still exist while its owned restriction is being restored.
                apps[old] = apps[old].copy(enabled = enabled, exemptUntil = 0)
            }
            store.save(apps)
            // Publish the user's selection before any potentially slow privileged restoration.
            mutable.value = mutable.value.copy(apps = apps)
            generation++
            focusWake.trySend(Unit)
            reconcile(context.applicationContext)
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
            reconcile(context.applicationContext)
        }
    }

    private suspend fun safelyReconcile(context: Context) {
        try { reconcile(context) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            mutable.value = mutable.value.copy(message = "Power recovery pending: ${error.message ?: "unavailable"}")
        }
    }

    private suspend fun reconcile(context: Context) {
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
        val updated = mutableListOf<ManagedApp>()
        for (item in saved) {
            if (!matches(context, item)) {
                messages += "${item.pkg}: removed stale app identity"
                continue
            }
            val until = BatteryExemptionPolicy.bounded(item.exemptUntil, now)
            val paused = BatteryExemptionPolicy.active(until, now, foreground == item.pkg)
            var next = item.copy(exemptUntil = if (paused) until else 0)
            val session = ShizukuConnection.state.value.generation
            val elapsed = android.os.SystemClock.elapsedRealtime()
            val cached = verified[item.pkg]
            if (item.owned && !(cached != null && cached.app == item && cached.paused == paused &&
                    cached.session == session && elapsed - cached.at < 60_000)) {
                try {
                    val owns = RogPowerControls.ownsRestriction(context, item.pkg, item.uid)
                    if (!item.enabled || paused) {
                        if (owns) RogPowerControls.setAppRestriction(context, item.pkg, false)
                    } else if (!owns) {
                        RogPowerControls.setAppRestriction(context, item.pkg, true)
                        // An existing external restriction is never claimed.
                        if (!RogPowerControls.ownsRestriction(context, item.pkg, item.uid)) next = next.copy(owned = false)
                    } else if (RogPowerControls.restrictionMode(item.pkg) != "ignore") {
                        // Retire the ownership record without changing the external value.
                        RogPowerControls.setAppRestriction(context, item.pkg, false)
                        messages += "${item.pkg}: background policy changed externally"
                        next = next.copy(owned = false)
                    }
                    verified[item.pkg] = Verification(next, paused, session, elapsed)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { messages += "${item.pkg}: background policy pending (${error.message})" }
            }
            if (next.enabled || next.owned && RogPowerControls.ownsRestriction(context, next.pkg, next.uid)) updated += next
        }
        if (updated != store.apps()) store.save(updated)
        verified.keys.retainAll(updated.map { it.pkg }.toSet())
        val wanted = store.global || updated.any { it.enabled }
        val expiry = updated.filter { it.enabled && it.pkg != foreground && it.exemptUntil > now }
            .minOfOrNull { it.exemptUntil }
        // Schedule before touching device-wide settings so a crash leaves a recovery path.
        syncObserver(context, wanted)
        val screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive == true
        val selected = updated.firstOrNull { it.enabled && it.pkg == foreground }
        val exempt = selected?.let { BatteryExemptionPolicy.active(it.exemptUntil, now, true) } == true
        val androidSaver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode
        // A Hail-owned Android saver lease must never keep the policy alive after its trigger ends.
        val androidOwned = PowerOwnershipJournal(context).read().any { it.key == "android_saver" }
        val following = PowerOwnership.followExternal(store.followAndroid, androidSaver, androidOwned)
        val active = PowerOwnership.foregroundTarget(store.global || following, selected != null, exempt, foreground != null)
        val expected = selected?.pkg
        val focusEpoch = focus.snapshot().epoch
        val always = (store.global || following) && !(selected != null && exempt)
        // Focus callbacks update independently of the reconciliation lock. A slow ASUS
        // transition must stop as soon as the selected app leaves the foreground.
        val stillActive = {
            (always && (store.global || context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true)) ||
                (expected != null && !exempt && interactiveUnlocked(context) &&
                focus.snapshot().let { it.epoch == focusEpoch &&
                    it.key?.takeUnless { key -> AppKey.isSecondary(key) }?.let(AppKey::packageOf) == expected })
        }
        val result = UnifiedPowerEngine.reconcile(context, active, screenOn, store.display,
            acquire = RogPowerControls.available, generation = generation, stillActive = stillActive)
        messages += result.messages
        try {
            BatteryRecoveryWork.sync(context, UnifiedPowerEngine.nativeQualified(context) || store.followAndroid || wanted || updated.isNotEmpty() || result.pending > 0, expiry, now)
        } catch (error: Exception) {
            messages += "Recovery scheduling unavailable: ${error.message}"
        }
        if (result.pending > 0 && !RogPowerControls.available) messages += "Reconnect Shizuku to restore saved settings"
        val notify = selected?.pkg
        if (notify != null) showNotification(context, notify, exempt)
        else if (notificationsFor != null) context.getSystemService(NotificationManager::class.java)?.cancel(8043)
        notificationsFor = notify
        if (wanted && !ForegroundPrivacyEvents.observerActive) messages += "Foreground observer unavailable; check firewall working mode"
        if (selected != null && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            messages += "Notification permission required for the pause action"
        val status = messages.joinToString("\n").ifEmpty { if (active) "Power policy requested" else "Battery Saver inactive" }
        val ultraConfirmed = active && result.messages.any { it == "ASUS Ultra Durable selectors confirmed" }
        mutable.value = Snapshot(updated, store.global, store.display, foreground, status, result.pending, wanted,
            store.followAndroid, context.getSystemService(PowerManager::class.java)?.isPowerSaveMode,
            ultraConfirmed, active)
    }

    private fun showNotification(context: Context, pkg: String, exempt: Boolean) {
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
            .setContentText(if (exempt) "Hail Battery Saver temporarily paused" else "Hail Battery Saver active")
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

