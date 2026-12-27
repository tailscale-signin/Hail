package com.aistra.hail.firewall.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.utils.FirewallUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

class FirewallControlReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "FirewallControl"
        private const val SHIZUKU_WAIT_MAX_ATTEMPTS = 10
        private const val SHIZUKU_WAIT_DELAY_MS = 300L
        const val EXTRA_AUTOMATION_EVENT = "com.aistra.hail.firewall.EXTRA_AUTOMATION_EVENT"
        const val EXTRA_REAPPLY_PACKAGE = "com.aistra.hail.firewall.EXTRA_REAPPLY_PACKAGE"
    }

    private fun finishDelivery(delivery: BroadcastReceiver.PendingResult) {
        try { delivery.finish() }
        catch (_: RuntimeException) { android.util.Log.w(TAG, "Broadcast completion failed") }
    }

    private suspend fun waitForShizukuBinder() {
        repeat(SHIZUKU_WAIT_MAX_ATTEMPTS) { attempt ->
            if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return
            if (attempt < SHIZUKU_WAIT_MAX_ATTEMPTS - 1) delay(SHIZUKU_WAIT_DELAY_MS)
        }
        android.util.Log.w(TAG, "Shizuku binder not available after $SHIZUKU_WAIT_MAX_ATTEMPTS attempts")
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MainActivity.ACTION_FIREWALL_CONTROL) return

        val enabled = intent.getBooleanExtra(MainActivity.EXTRA_FIREWALL_ENABLED, false)
        val csv = intent.getStringExtra(MainActivity.EXTRA_PACKAGES_CSV)
        val automationEvent = intent.getBooleanExtra(EXTRA_AUTOMATION_EVENT, false)
        val reapplyKey = intent.getStringExtra(EXTRA_REAPPLY_PACKAGE)
        // Explicit profile/tile/widget requests receive the same durable admission and process
        // lifetime as the main control, before binder waits or the broadcast callback returns.
        if (!automationEvent && csv == null && reapplyKey == null) {
            val command = FirewallOperations.toggle(context, enabled)
            // Background external requests may lack a foreground-start allowance. Retain the
            // receiver briefly as a fallback without exceeding its deadline or cancelling work.
            val delivery = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    withTimeoutOrNull(8_000) { command.await() }
                } catch (_: Exception) {
                    android.util.Log.w(TAG, "Accepted control did not complete during broadcast delivery")
                } finally { finishDelivery(delivery) }
            }
            return
        }
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                if (prefs.getString(MainActivity.KEY_WORKING_MODE, "SHIZUKU") == "SHIZUKU") {
                    waitForShizukuBinder()
                }
                val keys = csv?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                android.util.Log.d(TAG, "state=$enabled delta=${keys?.size ?: "global"}")

                if (keys == null) {
                    if (reapplyKey != null) FirewallUtils.refreshEnabled(context, prefs, reapplyKey)
                    else FirewallUtils.toggle(context, prefs, enabled, onlyIfRequested = automationEvent)
                    return@launch
                }
                val ready = if (prefs.getString(MainActivity.KEY_WORKING_MODE, "SHIZUKU") == "ROOT") {
                    val allowed = FirewallUtils.checkBackendReady(context, showToast = false)
                    if (!allowed && !automationEvent) withContext(Dispatchers.Main) {
                        Toast.makeText(context, R.string.hail_fw_root_not_found_message, Toast.LENGTH_SHORT).show()
                    }
                    allowed
                } else withContext(Dispatchers.Main) {
                    FirewallUtils.checkBackendReady(context, showToast = !automationEvent)
                }
                if (!ready) return@launch
                val ok = FirewallUtils.applyDelta(context, prefs, keys, enabled,
                    syncSelection = !automationEvent, onlyIfRequested = automationEvent)
                if (!ok && automationEvent) {
                    warnScreenLockFailure(context, FirewallUtils.firewallMode(prefs))
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, context.getString(R.string.hail_fw_error_format, t.message), Toast.LENGTH_SHORT).show()
                }
            } finally {
                finishDelivery(pending)
            }
        }
    }

    private suspend fun warnScreenLockFailure(context: Context, mode: FirewallMode) {
        if (!mode.watchesScreenLock()) return
        withContext(Dispatchers.Main) {
            Toast.makeText(context, context.getString(R.string.hail_fw_screen_lock_mode_operation_failed), Toast.LENGTH_SHORT).show()
        }
    }
}
