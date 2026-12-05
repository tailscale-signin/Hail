package com.aistra.hail.firewall.ui

import android.content.Context
import android.widget.Toast
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.utils.FirewallControlPresentation
import com.aistra.hail.firewall.utils.FirewallControlTrace
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FirewallOperationReceipt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A user-requested rule change finishes even when its tab is replaced or rotated.
 * Only application context is retained; the screen awaits a result within its view lifecycle.
 */
object FirewallOperations {
    data class State(val pending: Int = 0, val requestedEnabled: Boolean? = null) {
        val busy: Boolean get() = pending != 0
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = FirewallOperationQueue(scope)
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun toggle(context: Context, enable: Boolean): Deferred<FirewallOperationReceipt> = submit(context, enable) { app ->
        FirewallUtils.toggleResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), enable)
    }

    /** Null means an atomic inverse of durable intent when this queued action actually runs. */
    fun control(context: Context, source: FirewallControlTrace.Source,
                enable: Boolean? = null): Deferred<FirewallOperationReceipt> {
        val trace = FirewallControlTrace.begin(context, source, enable)
        return submit(context, enable) { app ->
            trace.started()
            try {
                val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                val receipt = if (enable == null) FirewallUtils.toggleRequestedResult(app, prefs)
                    else FirewallUtils.toggleResult(app, prefs, enable)
                trace.completed(receipt)
                runCatching {
                    val state = FirewallControlPresentation.state(app, prefs).copy(busy = false)
                    val message = listOf(FirewallControlPresentation.title(app, state),
                        FirewallControlPresentation.detail(app, state)).filter(String::isNotBlank).joinToString(" · ")
                    Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
                }
                receipt
            } catch (cancelled: CancellationException) {
                trace.failed(true)
                throw cancelled
            } catch (failure: Exception) {
                trace.failed(false)
                runCatching { Toast.makeText(app, R.string.hail_fw_control_action_failed, Toast.LENGTH_SHORT).show() }
                throw failure
            }
        }
    }

    fun delta(context: Context, keys: List<String>, block: Boolean): Deferred<FirewallOperationReceipt> {
        val targets = keys.toList()
        return submit(context, null) { app ->
            FirewallUtils.deltaResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE),
                targets, block, syncSelection = false)
        }
    }

    fun scope(context: Context, key: String, restriction: String?): Deferred<FirewallOperationReceipt> = submit(context, null) { app ->
        FirewallUtils.scopeResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), key, restriction)
    }

    fun recover(context: Context, backend: String): Deferred<FirewallOperationReceipt> = submit(context, null) { app ->
        FirewallUtils.recoverResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), backend)
    }

    fun reconcile(context: Context): Deferred<FirewallOperationReceipt> = submit(context, null) { app ->
        FirewallUtils.reconcileResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE))
    }

    private fun submit(context: Context, enable: Boolean?, action: suspend (Context) -> FirewallOperationReceipt): Deferred<FirewallOperationReceipt> {
        val app = context.applicationContext
        return queue.submit(onQueued = {
                mutableState.value = State(mutableState.value.pending + 1, enable ?: mutableState.value.requestedEnabled)
            }, onFinished = {
                val remaining = (mutableState.value.pending - 1).coerceAtLeast(0)
                mutableState.value = State(remaining, mutableState.value.requestedEnabled.takeIf { remaining > 0 })
            }) { action(app) }
    }
}
