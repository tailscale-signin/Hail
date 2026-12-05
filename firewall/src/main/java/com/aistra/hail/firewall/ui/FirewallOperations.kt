package com.aistra.hail.firewall.ui

import android.content.Context
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FirewallOperationReceipt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A user-requested rule change finishes even when its tab is replaced or rotated.
 * Only application context is retained; the screen awaits a result within its view lifecycle.
 */
object FirewallOperations {
    data class State(val pending: Int = 0, val requestedEnabled: Boolean? = null) {
        val busy: Boolean get() = pending != 0
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun toggle(context: Context, enable: Boolean): Deferred<FirewallOperationReceipt> = submit(context, enable) { app ->
        FirewallUtils.toggleResult(app, app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), enable)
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
        return scope.async {
            mutableState.value = State(mutableState.value.pending + 1, enable ?: mutableState.value.requestedEnabled)
            try {
                mutex.withLock { action(app) }
            } finally {
                val remaining = (mutableState.value.pending - 1).coerceAtLeast(0)
                mutableState.value = State(remaining, mutableState.value.requestedEnabled.takeIf { remaining > 0 })
            }
        }
    }
}
