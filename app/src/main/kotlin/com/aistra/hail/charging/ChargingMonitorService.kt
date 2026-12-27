package com.aistra.hail.charging

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aistra.hail.R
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
    // Battery broadcasts include voltage/current noise. Wake only on policy-relevant changes.
    private var lastBatteryKey: List<Int>? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                val key = listOf(intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                    intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
                    intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
                    if (temp in 0..450) 1 else 0)
                if (lastBatteryKey == key) return
                lastBatteryKey = key
            }
            wake.trySend(Unit)
        }
    }
    override fun onCreate() {
        super.onCreate()
        running = true
        val manager = requireNotNull(getSystemService(NotificationManager::class.java))
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Battery protection", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION, notification("Starting hardware charging monitor"))
        ContextCompat.registerReceiver(this, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        scope.launch { ShizukuConnection.state.collect { wake.trySend(Unit) } }
        scope.launch {
            while (true) {
                ChargingRuntime.tick(this@ChargingMonitorService)
                val store = ChargingStore(this@ChargingMonitorService)
                if (!store.config().enabled && !store.pending()) {
                    stopSelf()
                    break
                }
                try {
                    manager.notify(NOTIFICATION, notification(ChargingRuntime.state.value.message))
                } catch (failure: RuntimeException) {
                    // A denied notification must never interrupt a pending charging restoration.
                    com.aistra.hail.utils.HLog.e(failure)
                }
                // Observe immediately on plug/unplug/level changes, and periodically for manual overrides.
                withTimeoutOrNull(if (ChargingRuntime.state.value.battery?.wired == true || store.pending()) 60_000L else 300_000L) {
                    wake.receive()
                }
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        wake.trySend(Unit)
        return START_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        running = false
        if (receiverRegistered) unregisterReceiver(receiver)
        scope.cancel()
        super.onDestroy()
    }
    private fun notification(message: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_round_frozen).setContentTitle("Smart bypass charging")
        .setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message))
        .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(PendingIntent.getActivity(this, 801,
            Intent(this, ChargingSettingsActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        .build()
    companion object {
        private const val CHANNEL = "hail_hardware_charging"
        private const val NOTIFICATION = 8042
        @Volatile private var running = false
        fun start(context: Context): Boolean = if (!com.aistra.hail.rog.RogDevice.isAsus) false else try {
            ContextCompat.startForegroundService(context, Intent(context, ChargingMonitorService::class.java))
            true
        } catch (_: RuntimeException) { false }
        fun resumeIfNeeded(context: Context) {
            if (!com.aistra.hail.rog.RogDevice.isAsus) return
            val store = ChargingStore(context)
            if (!running && (store.config().enabled || store.pending())) start(context)
        }
    }
}

class ChargingBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!com.aistra.hail.rog.RogDevice.isAsus) return
        val store = ChargingStore(context)
        if (store.pending() || store.config().enabled && store.config().boot) ChargingMonitorService.start(context)
    }
}
