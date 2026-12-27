package com.aistra.hail.firewall.services

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Keeps accepted controls running after SystemUI unbinds the Quick Settings tile. */
class FirewallControlService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null
    private var latestStartId = 0
    private var initialized = false
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.hail_fw_control_notification_channel_name))
                .setDescription(getString(R.string.hail_fw_control_notification_channel_description))
                .setSound(null, null)
                .setVibrationEnabled(false)
                .setShowBadge(false)
                .build()
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        initialized = false
        stopping = false
        try {
            // Promote before touching the queue: a tile click's foreground-start allowance
            // can expire while another operation is applying or verifying a large rule set.
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        } catch (failure: RuntimeException) {
            Log.w(TAG, "foreground_promotion_failed: ${failure.javaClass.simpleName}")
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        try {
            // Redelivery only recovers stored explicit intent. A completed request is already
            // acknowledged, so a late service callback cannot invert the firewall a second time.
            FirewallOperations.recoverPendingControls(applicationContext)
        } catch (failure: RuntimeException) {
            Log.w(TAG, "control_recovery_failed: ${failure.javaClass.simpleName}")
            if (stopSelfResult(startId)) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            return START_NOT_STICKY
        }
        initialized = true
        if (observer?.isActive != true) observer = scope.launch {
            FirewallOperations.state.collect { stopWhenDrained() }
        }
        stopWhenDrained()
        return START_REDELIVER_INTENT
    }

    private fun stopWhenDrained() {
        if (!initialized || stopping || FirewallOperations.state.value.busy ||
            FirewallOperations.hasPendingControls(applicationContext)) return

        // A newer start can be waiting in Android's service queue even when this instance has
        // finished its work. Do not remove the notification belonging to that newer start.
        if (stopSelfResult(latestStartId)) {
            stopping = true
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.hail_fw_ic_quick_tile)
            .setContentTitle(getString(R.string.hail_fw_control_updating))
            .setContentText(getString(R.string.hail_fw_control_notification_progress))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()
    }

    companion object {
        private const val TAG = "FirewallControlService"
        private const val CHANNEL_ID = "firewall_control_progress"
        const val NOTIFICATION_ID = 4004

        /** Call immediately after durable admission, before any asynchronous queue wait. */
        fun start(context: Context): Boolean {
            val app = context.applicationContext
            return try {
                // The compat wrapper discards the platform's nullable service component.
                val intent = Intent(app, FirewallControlService::class.java)
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
                started != null
            } catch (failure: RuntimeException) {
                // The caller still owns the durable request and can run or recover it through
                // the application queue if this device rejects a foreground service start.
                Log.w(TAG, "foreground_start_failed: ${failure.javaClass.simpleName}")
                false
            }
        }
    }
}
