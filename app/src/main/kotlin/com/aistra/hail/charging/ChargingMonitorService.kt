package com.aistra.hail.charging

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aistra.hail.R
import com.aistra.hail.utils.HLog
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Visible, opt-in monitor; no wakelock, no exact alarms, no battery safety overrides. */
class ChargingMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var receiverRegistered = false
    private var promoted = false
    // Battery broadcasts include voltage/current noise. Wake only on policy-relevant changes.
    private var lastBatteryKey: List<Int>? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                val key = listOf(intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                    intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
                    intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
                    if (temp in 0..600) 1 else 0)
                if (lastBatteryKey == key) return
                lastBatteryKey = key
            }
            if (intent.action == Intent.ACTION_POWER_DISCONNECTED) ChargingRuntime.onPowerDisconnected()
            wake.trySend(Unit)
        }
    }
    // React to a native or Game Genie change at once instead of at the next periodic check.
    private val modeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { wake.trySend(Unit) }
    }
    override fun onCreate() {
        super.onCreate()
        running = true
        val manager = requireNotNull(getSystemService(NotificationManager::class.java))
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Battery protection", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel(ALERTS, "Battery protection alerts", NotificationManager.IMPORTANCE_DEFAULT))
        }
        try { startForeground(NOTIFICATION, notification("Starting hardware charging monitor")) }
        catch (error: RuntimeException) {
            // Android can restart this service in the background and then refuse its foreground state.
            // The recovery work and the next visit to Hail continue from the saved policy.
            HLog.e(error)
            running = false
            stopSelf()
            return
        }
        promoted = true
        ChargingRecoveryWork.sync(this)
        ContextCompat.registerReceiver(this, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        runCatching {
            contentResolver.registerContentObserver(Settings.Global.getUriFor(AsusGlobalModeProfile.KEY), false, modeObserver)
            contentResolver.registerContentObserver(Settings.System.getUriFor("pass_through"), false, modeObserver)
        }
        scope.launch { ShizukuConnection.state.collect { wake.trySend(Unit) } }
        scope.launch {
            while (true) {
                ChargingRuntime.tick(this@ChargingMonitorService)
                val store = ChargingStore(this@ChargingMonitorService)
                val state = ChargingRuntime.state.value
                runCatching {
                    if (state.attention) manager.notify(ALERT, alert(state.message)) else manager.cancel(ALERT)
                }
                if (!store.config().enabled && !store.pending()) {
                    ChargingRecoveryWork.sync(this@ChargingMonitorService)
                    stopSelf()
                    break
                }
                runCatching { manager.notify(NOTIFICATION, notification(state.message)) }
                // Observe immediately on plug/unplug/level/mode changes, and periodically as a fallback.
                withTimeoutOrNull(ChargingRuntime.recheckMs) { wake.receive() }
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!promoted) return START_NOT_STICKY
        wake.trySend(Unit)
        return START_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        running = false
        if (receiverRegistered) unregisterReceiver(receiver)
        runCatching { contentResolver.unregisterContentObserver(modeObserver) }
        scope.cancel()
        super.onDestroy()
    }
    private fun notification(message: String) = builder(CHANNEL, "Smart bypass charging", message)
        .setOngoing(true).build()
    private fun alert(message: String) = builder(ALERTS, "Check bypass charging", message).build()
    private fun builder(channel: String, title: String, message: String) = NotificationCompat.Builder(this, channel)
        .setSmallIcon(R.drawable.ic_round_frozen).setContentTitle(title)
        .setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message))
        .setOnlyAlertOnce(true).setContentIntent(PendingIntent.getActivity(this, 801,
            Intent(this, ChargingSettingsActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    companion object {
        private const val CHANNEL = "hail_hardware_charging"
        private const val ALERTS = "hail_hardware_charging_alerts"
        private const val NOTIFICATION = 8042
        private const val ALERT = 8044
        @Volatile private var running = false
        fun start(context: Context): Boolean = if (!com.aistra.hail.rog.RogDevice.isAsus) false else try {
            ContextCompat.startForegroundService(context, Intent(context, ChargingMonitorService::class.java))
            true
        } catch (_: RuntimeException) { false }
        fun resumeIfNeeded(context: Context) {
            if (!com.aistra.hail.rog.RogDevice.isAsus) return
            val store = ChargingStore(context)
            if (!running && (store.config().enabled || store.pending())) start(context)
            ChargingRecoveryWork.sync(context)
        }
    }
}

class ChargingBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!com.aistra.hail.rog.RogDevice.isAsus) return
        val store = ChargingStore(context)
        if (store.pending() || store.config().enabled && store.config().boot) {
            ChargingMonitorService.start(context)
            ChargingRecoveryWork.sync(context)
        }
    }
}
