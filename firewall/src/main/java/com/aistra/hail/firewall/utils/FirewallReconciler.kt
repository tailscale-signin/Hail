package com.aistra.hail.firewall.utils

import android.content.Context
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import com.aistra.hail.firewall.shizuku.HelperMigrationPolicy
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.services.ScreenLockMonitorService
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
    private val gate = FirewallReconciliationGate()
    val isRunning: Boolean get() = gate.isRunning()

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
            ForegroundDetectionService.sync(app)
            ScreenLockMonitorService.sync(app)
            request(app)
            // A compatible helper can be published without changing the host server
            // generation. Reopen only saved authorized debt.
            scope.launch {
                ShizukuUserServiceManager.availability.collect { available ->
                    if (available && WorkingMode.of(app) == WorkingMode.SHIZUKU &&
                        ManualFirewallState.hasHelperUpgradeDebt(prefs)) request(app)
                }
            }
            FirewallShizukuConnection.states().map { it.ready to it.generation }.distinctUntilChanged().collect { (ready, _) ->
                if (ready && WorkingMode.of(app) == WorkingMode.SHIZUKU) {
                    FirewallUtils.stateLock.withLock { ManualFirewallState.recordBackendReady(prefs) }
                    request(app)
                }
            }
        }
    }

    fun request(context: Context) {
        val app = context.applicationContext
        if (gate.request()) runWorker(app)
    }

    private fun runWorker(app: Context) {
        scope.launch {
            val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            var servedRevision = gate.revision()
            try {
                do {
                    servedRevision = gate.revision()
                    // Do not repeatedly replay permanently refused system-UID writes on an
                    // older helper. A new compatible helper can reopen only the saved upgrade debt.
                    if (WorkingMode.of(app) == WorkingMode.SHIZUKU &&
                        ManualFirewallState.hasHelperUpgradeDebt(prefs) &&
                        FirewallUtils.checkBackendReady(app, showToast = false)) {
                        // The existing manager retains any old helper needed for recovery.
                        // Binding can wait; never hold the policy mutation lock over it.
                        val helper = ShizukuUserServiceManager.obtain(app)
                        if (helper != null) FirewallUtils.stateLock.withLock {
                            if (WorkingMode.of(app) == WorkingMode.SHIZUKU &&
                                HelperMigrationPolicy.supportsSystemUidRules(ShizukuUserServiceManager.protocolVersion(helper)) &&
                                FirewallShizukuConnection.refresh().ready) {
                                ManualFirewallState.rearmHelperUpgradeRetries(prefs)
                            }
                        }
                    }
                    for (delayMs in FirewallRetryPolicy.delaysMs) {
                        if (!ManualFirewallState.hasPending(prefs) || ManualFirewallState.retryableKeys(prefs).isEmpty()) break
                        delay(delayMs)
                        if (!FirewallUtils.checkBackendReady(app, showToast = false)) break
                        FirewallUtils.reconcileResult(app, prefs, retryableOnly = true)
                    }
                    // Only a new external event earns another pass; our own receipts never request one.
                } while (gate.revision() != servedRevision)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) {
                // Durable pending state remains available to an explicit retry after recovery.
                Log.w("FirewallReconciler", "Reconciliation paused; pending policy was retained")
            } finally {
                prefs.edit().putBoolean(ManualFirewallState.KEY_RECONCILING, false).apply()
                if (gate.finish(servedRevision)) runWorker(app)
            }
        }
    }
}
