package com.aistra.hail.firewall.receivers

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.UserManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.services.AppMonitorService
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.ManualFirewallState
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val CHANNEL_ID = "shizuwall_boot_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        Log.d(TAG, "onReceive action=$action")

        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            Log.d(TAG, "Ignoring action: $action")
            return
        }

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                handleBootEvent(appContext, action)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun handleBootEvent(context: Context, action: String?) {
        val dpPrefs = getDeviceProtectedPrefs(context)
        val normalPrefs = getCredentialProtectedPrefsOrNull(context)

        val appMonitorEnabled = readBoolean(dpPrefs, normalPrefs, MainActivity.KEY_APP_MONITOR_ENABLED, false)
        val autoFirewallEnabled = readBoolean(dpPrefs, normalPrefs, MainActivity.KEY_AUTO_FIREWALL_NEW_APPS, false)
        val firewallStatusNotificationEnabled = readBoolean(dpPrefs, normalPrefs, MainActivity.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION, false)
        val floatingButtonEnabled = readBoolean(dpPrefs, normalPrefs, com.aistra.hail.firewall.services.FloatingButtonService.KEY_FLOATING_BUTTON_ENABLED, false)
        Log.d(TAG, "prefs: appMonitorEnabled=$appMonitorEnabled, autoFirewallEnabled=$autoFirewallEnabled, firewallStatusNotificationEnabled=$firewallStatusNotificationEnabled, floatingButtonEnabled=$floatingButtonEnabled")

        if (appMonitorEnabled || autoFirewallEnabled || firewallStatusNotificationEnabled) {
            val monitorIntent = Intent(context, AppMonitorService::class.java)
            context.startForegroundService(monitorIntent)
        }

        if (floatingButtonEnabled) {
            com.aistra.hail.firewall.services.FloatingButtonService.start(context)
        }

        if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED || normalPrefs == null) {
            Log.d(TAG, "Deferring firewall recovery until credential storage is unlocked")
            return
        }

        val (wasRequested, resume) = FirewallUtils.stateLock.withLock {
            // Credential-protected intent wins after unlock, including a stop while disconnected.
            // Only a genuinely absent legacy CP state may fall back to its DP mirror.
            if (!normalPrefs.contains(ManualFirewallState.KEY_INTENT) &&
                !normalPrefs.contains(MainActivity.KEY_FIREWALL_ENABLED)) {
                ManualFirewallState.recordIntent(normalPrefs,
                    dpPrefs.getBoolean(ManualFirewallState.KEY_INTENT,
                        dpPrefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)))
            }
            val requested = ManualFirewallState.intent(normalPrefs)
            // The protected boot event proves a reboot even when the old uptime was smaller.
            ManualFirewallState.initialize(context, normalPrefs, reboot = true)
            requested to ManualFirewallState.intent(normalPrefs)
        }
        syncDeviceProtectedState(dpPrefs, normalPrefs)
        if (!wasRequested) return

        if (resume) {
            val receipt = FirewallUtils.resumeAfterBootResult(context, normalPrefs)
            syncDeviceProtectedState(dpPrefs, normalPrefs)
            // An explicit stop may have arrived between initialization and this operation.
            if (!receipt.manualIntent) return
            if (receipt.success && receipt.errors.isEmpty()) {
                Log.d(TAG, "Verified firewall recovery after reboot via ${WorkingMode.of(context)}")
                return
            }
            Log.w(TAG, "Firewall recovery remains pending; requested policy and ownership were retained")
            postBootNotification(context, R.string.hail_fw_firewall_reboot_apply_failed_message)
        } else {
            postBootNotification(context, R.string.hail_fw_firewall_reboot_message)
        }
    }

    private fun syncDeviceProtectedState(target: SharedPreferences, source: SharedPreferences) {
        val edit = target.edit()
            .putBoolean(ManualFirewallState.KEY_INTENT, ManualFirewallState.intent(source))
            .putBoolean(MainActivity.KEY_FIREWALL_ENABLED, FirewallUtils.loadFirewallEnabled(source))
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
        if (source.contains(MainActivity.KEY_FIREWALL_SAVED_ELAPSED))
            edit.putLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, source.getLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, -1))
        else edit.remove(MainActivity.KEY_FIREWALL_SAVED_ELAPSED)
        edit.apply()
    }

    private fun getDeviceProtectedPrefs(context: Context): SharedPreferences {
        return try {
            val dpCtx = context.createDeviceProtectedStorageContext()
            dpCtx.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to access device-protected prefs, falling back to normal prefs", e)
            context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        }
    }

    private fun getCredentialProtectedPrefsOrNull(context: Context): SharedPreferences? {
        val userManager = context.getSystemService(UserManager::class.java)
        if (userManager != null && !userManager.isUserUnlocked) {
            Log.d(TAG, "Credential-protected prefs unavailable until user unlock")
            return null
        }

        return try {
            context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Credential-protected prefs unavailable", e)
            null
        }
    }

    private fun source(primary: SharedPreferences, fallback: SharedPreferences?, key: String): SharedPreferences? =
        if (primary.contains(key)) primary else fallback

    private fun readBoolean(primary: SharedPreferences, fallback: SharedPreferences?, key: String, defaultValue: Boolean): Boolean =
        source(primary, fallback, key)?.getBoolean(key, defaultValue) ?: defaultValue

    private fun postBootNotification(context: Context, messageRes: Int) {
        createChannelIfNeeded(context)
        val intentToOpen = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            0,
            intentToOpen,
            PendingIntent.FLAG_IMMUTABLE
        )

        val title = context.getString(R.string.hail_fw_firewall_reboot_title)
        val text = context.getString(messageRes)

        val notifBuilder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.hail_fw_ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notifBuilder.build())
            Log.d(TAG, "Posted boot notification (id=$NOTIFICATION_ID)")
        } catch (se: SecurityException) {
            Log.w(TAG, "Failed to post notification: missing permission or security error", se)
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error while posting notification", e)
        }
    }

    private fun createChannelIfNeeded(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ShizuWall boot notifications",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications about firewall status after device reboot"
            }
            nm.createNotificationChannel(channel)
            Log.d(TAG, "Created notification channel $CHANNEL_ID")
        }
    }
}
