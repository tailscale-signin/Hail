package com.aistra.hail.firewall.utils

import android.content.Context
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import com.aistra.hail.firewall.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CancellationException
import android.util.Log

/** Bounded, target-only recovery. Every mutation still passes fresh ownership/readback checks. */
object FirewallReconciler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initialized = AtomicBoolean(false)
    private val running = AtomicBoolean(false)

    fun initialize(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            try {
                FirewallUtils.stateLock.withLock { ManualFirewallState.initialize(app, prefs) }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) {
                Log.w("FirewallReconciler", "Policy initialization could not be persisted")
                return@launch
            }
            request(app)
            FirewallShizukuConnection.states().map { it.ready to it.generation }.distinctUntilChanged().collect { (ready, _) ->
                if (ready && WorkingMode.of(app) == WorkingMode.SHIZUKU) request(app)
            }
        }
    }

    fun request(context: Context) {
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            try {
                for (delayMs in FirewallRetryPolicy.delaysMs) {
                    if (!ManualFirewallState.hasPending(prefs) || ManualFirewallState.retryableKeys(prefs).isEmpty()) break
                    delay(delayMs)
                    if (!FirewallUtils.checkBackendReady(app, showToast = false)) break
                    FirewallUtils.reconcileResult(app, prefs, retryableOnly = true)
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) {
                // Durable pending state remains available to an explicit retry after recovery.
                Log.w("FirewallReconciler", "Reconciliation paused; pending policy was retained")
            } finally {
                prefs.edit().putBoolean(ManualFirewallState.KEY_RECONCILING, false).apply()
                running.set(false)
            }
        }
    }
}
