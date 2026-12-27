package com.aistra.hail.firewall.ui

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.model.Profile
import com.aistra.hail.firewall.services.FirewallControlService
import com.aistra.hail.firewall.utils.FirewallControlPresentation
import com.aistra.hail.firewall.utils.FirewallControlRequests
import com.aistra.hail.firewall.utils.FirewallControlTrace
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FirewallOperationReceipt
import com.aistra.hail.firewall.utils.FirewallReconciler
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.TimedFirewallPauses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import org.json.JSONObject

/**
 * Owns accepted controls independently of the screen/tile that submitted them. Explicit desired
 * state is durable before waiting for a rule lock, and an Android service owns active execution.
 */
object FirewallOperations {
    data class State(val pending: Int = 0, val requestedEnabled: Boolean? = null) {
        val busy: Boolean get() = pending != 0
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = FirewallOperationQueue(scope)
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private val admitted = mutableSetOf<Long>()
    private val interrupted = mutableSetOf<Long>()

    fun toggle(context: Context, enable: Boolean): Deferred<FirewallOperationReceipt> =
        requestControl(context, source = null, enable)

    /** Null is inverted exactly once against the latest accepted intent, before any async work. */
    fun control(context: Context, source: FirewallControlTrace.Source,
                enable: Boolean? = null): Deferred<FirewallOperationReceipt> = requestControl(context, source, enable)

    /** Capture the profile in the same durable admission as On, before a receiver or tile returns. */
    fun activateProfile(context: Context, profile: Profile,
        source: FirewallControlTrace.Source? = null): Deferred<FirewallOperationReceipt> =
        requestControl(context, source, enable = true, profile = profile)

    @Synchronized private fun requestControl(context: Context, source: FirewallControlTrace.Source?,
        enable: Boolean?, profile: Profile? = null): Deferred<FirewallOperationReceipt> {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val previousId = runCatching { FirewallControlRequests.pending(prefs)?.id }.getOrNull()
        return try {
            val request = FirewallControlRequests.admit(app, prefs, enable, source, profile)
            interrupted.clear()
            enqueueControl(app, request, startService = true)
        } catch (failure: Exception) {
            // Preserve an older successfully admitted command. Only quarantine a new identity
            // if storage failed even to restore its in-memory predecessor or queue submission failed.
            runCatching { FirewallControlRequests.pending(prefs)?.id }.getOrNull()?.takeIf { it != previousId }?.let {
                admitted.remove(it)
                interrupted.add(it)
            }
            source?.let { FirewallControlTrace.begin(app, it, enable).failed(false) }
            Log.w("FirewallControl", "Could not admit control [POLICY_STORE_FAILED]")
            runCatching { Toast.makeText(app, R.string.hail_fw_control_action_failed, Toast.LENGTH_SHORT).show() }.onFailure {
                android.util.Log.w("HailFirewall", "Could not show firewall status")
            }
            CompletableDeferred<FirewallOperationReceipt>().also { it.completeExceptionally(failure) }
        }
    }

    /** Synchronous reservation prevents service redelivery and app startup from replaying twice. */
    @Synchronized fun recoverPendingControls(context: Context): Deferred<FirewallOperationReceipt>? {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        FirewallControlRequests.prepareForBoot(app, prefs)
        val request = FirewallControlRequests.pending(prefs) ?: return null
        if (request.id in admitted || request.id in interrupted) return null
        return enqueueControl(app, request, startService = false)
    }

    /** A failed attempt remains durable for process recovery, without an idle service retry loop. */
    @Synchronized fun hasPendingControls(context: Context): Boolean {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        return FirewallControlRequests.pending(prefs)?.id?.let { it !in interrupted } == true
    }

    private fun enqueueControl(app: Context, request: FirewallControlRequests.Request,
        startService: Boolean): Deferred<FirewallOperationReceipt> {
        check(admitted.add(request.id))
        val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val trace = request.source?.let { FirewallControlTrace.begin(app, it,
            if (request.toggle) null else request.enabled, request.enabled, request.id) }
        // Acquire the lifecycle owner during the user interaction allowance, not after a long
        // operation. A rejected start leaves both the application queue and durable request intact.
        if (startService) FirewallControlService.start(app)
        return submit(app, request.enabled) {
            trace?.started()
            try {
                val profile = try {
                    FirewallControlRequests.profile(request)
                } catch (failure: Exception) {
                    FirewallControlRequests.rejectProfile(prefs, request)
                    throw failure
                }
                val receipt = FirewallUtils.toggleResult(app, prefs, request.enabled, profile = profile)
                trace?.completed(receipt)
                val latest = FirewallControlRequests.complete(prefs, request)
                if (latest && profile != null && ManualFirewallState.hasPending(prefs)) FirewallReconciler.request(app)
                if (latest && (request.source != null || profile != null)) runCatching {
                    val presentation = FirewallControlPresentation.state(app, prefs).copy(busy = false)
                    val profileMessage = profile?.let { app.getString(R.string.hail_fw_profile_switched, it.name) }.orEmpty()
                    val message = listOf(profileMessage, FirewallControlPresentation.title(app, presentation),
                        FirewallControlPresentation.detail(app, presentation)).filter(String::isNotBlank).joinToString(" · ")
                    Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    android.util.Log.w("HailFirewall", "Could not show firewall status")
                }
                receipt
            } catch (cancelled: CancellationException) {
                synchronized(this) { interrupted.add(request.id) }
                trace?.failed(true)
                throw cancelled
            } catch (failure: Exception) {
                synchronized(this) { interrupted.add(request.id) }
                trace?.failed(false)
                runCatching { Toast.makeText(app, R.string.hail_fw_control_action_failed, Toast.LENGTH_SHORT).show() }.onFailure {
                    android.util.Log.w("HailFirewall", "Could not show firewall status")
                }
                throw failure
            } finally {
                synchronized(this) { admitted.remove(request.id) }
            }
        }
    }

    fun delta(context: Context, keys: List<String>, block: Boolean,
        syncSelection: Boolean = false): Deferred<FirewallOperationReceipt> {
        val targets = keys.toList()
        val operation = submit(context, null) { app ->
            FirewallUtils.deltaResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE),
                targets, block, syncSelection = syncSelection)
        }
        // A notification receiver has a bounded lifetime; the existing service owns ongoing work.
        if (syncSelection) FirewallControlService.start(context.applicationContext)
        return operation
    }

    /** Fresh per-app settings and mode migration are serialized with the actual firewall policy. */
    fun appModes(context: Context, expectedUids: Map<String, Int>, mode: Int): Deferred<FirewallOperationReceipt> {
        val identities = expectedUids.toMap()
        return submit(context, null) { app ->
            val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            withContext(Dispatchers.IO) {
                FirewallUtils.stateLock.withLock {
                    check(identities.isNotEmpty() && identities.all { (key, uid) ->
                        // A secondary-profile display cache is not installation evidence.
                        uid >= 0 && PerUidFirewall.resolveUidChecked(app, key) == uid
                    }) { "App identity changed; refresh the app list" }
                    TimedFirewallPauses.cancelForExplicitEdit(app, identities.keys, restoreSelection = true)
                    val beforeMode = prefs.getString(MainActivity.KEY_FIREWALL_MODE, null)
                    val beforeModes = prefs.getString(MainActivity.KEY_APP_MODES, "{}")
                    val plan = AppRuleEdits.plan(FirewallMode.fromName(beforeMode),
                        prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty(),
                        FirewallTargets.parseAppModes(beforeModes), identities.keys, mode)
                    val json = JSONObject()
                    plan.appModes.forEach { (key, value) -> json.put(key, value) }
                    PrivacyEnforcementCoordinator.invalidateEvidence()
                    val saved = prefs.edit().putString(MainActivity.KEY_FIREWALL_MODE, plan.mode.name)
                        .putString(MainActivity.KEY_APP_MODES, json.toString()).commit()
                    if (!saved) {
                        // SharedPreferences changes memory before reporting disk failure.
                        prefs.edit().putString(MainActivity.KEY_FIREWALL_MODE, beforeMode)
                            .putString(MainActivity.KEY_APP_MODES, beforeModes).commit()
                        error("Could not save firewall rules [POLICY_STORE_FAILED]")
                    }
                }
            }
            FirewallUtils.toggleResult(app, prefs, true, onlyIfRequested = true)
        }
    }

    /** Reapply a saved policy without turning an explicit manual Off back on. */
    fun refreshPolicy(context: Context): Deferred<FirewallOperationReceipt> = submit(context, null) { app ->
        FirewallUtils.toggleResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE),
            true, onlyIfRequested = true)
    }

    fun scope(context: Context, key: String, restriction: String?): Deferred<FirewallOperationReceipt> = submit(context, null) { app ->
        FirewallUtils.scopeResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), key, restriction)
    }

    fun scopes(context: Context, keys: Collection<String>, restriction: String?): Deferred<FirewallOperationReceipt> {
        val targets = keys.toList()
        return submit(context, null) { app ->
            FirewallUtils.scopesResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE),
                targets, restriction)
        }
    }

    fun recover(context: Context, backend: String): Deferred<FirewallOperationReceipt> = submit(context, null) { app ->
        FirewallUtils.recoverResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), backend)
    }

    fun reconcile(context: Context): Deferred<FirewallOperationReceipt> = submit(context, null) { app ->
        FirewallUtils.reconcileResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE))
    }

    internal fun timedPause(context: Context, key: String, durationMs: Long): Deferred<FirewallOperationReceipt> =
        submit(context, null) { app -> FirewallUtils.timedPauseResult(app,
            app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), key, durationMs) }

    internal fun resumeTimedPauses(context: Context, key: String? = null): Deferred<FirewallOperationReceipt> =
        submit(context, null) { app -> FirewallUtils.resumeTimedPausesResult(app,
            app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), key) }

    private fun submit(context: Context, enable: Boolean?, action: suspend (Context) -> FirewallOperationReceipt): Deferred<FirewallOperationReceipt> {
        val app = context.applicationContext
        return queue.submit(onQueued = {
                mutableState.update { State(it.pending + 1, enable ?: it.requestedEnabled) }
            }, onFinished = {
                mutableState.update {
                    val remaining = (it.pending - 1).coerceAtLeast(0)
                    State(remaining, it.requestedEnabled.takeIf { remaining > 0 })
                }
            }) { action(app) }
    }
}
