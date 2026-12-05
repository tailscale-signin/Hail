package com.aistra.hail.firewall.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.utils.FirewallControlTrace

/** Explicit user actions keep their displayed meaning even if an older notification is tapped. */
class FirewallToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val enable = when (intent.action) {
            ACTION_ENABLE -> true
            ACTION_DISABLE -> false
            else -> return
        }
        // Only enqueue here. A preceding batch may be longer than Android's broadcast
        // deadline; the application dispatcher owns completion independently.
        FirewallOperations.control(context, FirewallControlTrace.Source.NOTIFICATION, enable)
    }

    companion object {
        const val ACTION_ENABLE = "com.aistra.hail.firewall.action.ENABLE_MANUAL"
        const val ACTION_DISABLE = "com.aistra.hail.firewall.action.DISABLE_MANUAL"
    }
}
