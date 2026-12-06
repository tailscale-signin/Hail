package com.aistra.hail.firewall.utils

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.receivers.FirewallToggleReceiver
import com.aistra.hail.firewall.ui.MainActivity

internal object FirewallNotificationControls {
    fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun add(context: Context, prefs: SharedPreferences, builder: NotificationCompat.Builder): NotificationCompat.Builder {
        val enable = !ManualFirewallState.intent(prefs)
        return addAction(context, builder, enable)
    }

    /** Available before policy/journal reads; an old stop button can never turn the firewall on. */
    fun addExplicitStop(context: Context, builder: NotificationCompat.Builder): NotificationCompat.Builder =
        addAction(context, builder, enable = false)

    private fun addAction(context: Context, builder: NotificationCompat.Builder, enable: Boolean): NotificationCompat.Builder {
        val intent = Intent(context, FirewallToggleReceiver::class.java).setAction(
            if (enable) FirewallToggleReceiver.ACTION_ENABLE else FirewallToggleReceiver.ACTION_DISABLE)
        val pending = PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return builder.addAction(0, context.getString(if (enable) R.string.hail_fw_control_enable_action
            else R.string.hail_fw_control_disable_action), pending)
    }
}
