package com.aistra.hail.utils

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.app.usage.UsageEvents
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.getSystemService
import com.aistra.hail.app.HailData

object HSystem {
    fun isInteractive(context: Context): Boolean {
        val powerManger = context.getSystemService<PowerManager>()!!
        return powerManger.isInteractive
    }

    fun isCharging(context: Context): Boolean {
        val batteryStatus = IntentFilter(Intent.ACTION_BATTERY_CHANGED).let { filter ->
            context.registerReceiver(null, filter)
        }
        val status = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    @Suppress("SameParameterValue")
    private fun checkOp(context: Context, op: String): Boolean {
        val opsManager = context.getSystemService<AppOpsManager>() ?: return false
        return try {
            // On API 36+ the checked form also evaluates foreground restrictions.
            val result = if (android.os.Build.VERSION.SDK_INT in 29..35) {
                @Suppress("DEPRECATION")
                opsManager.unsafeCheckOpNoThrow(op, android.os.Process.myUid(), context.packageName)
            } else {
                opsManager.checkOpNoThrow(op, android.os.Process.myUid(), context.packageName)
            }
            result == AppOpsManager.MODE_ALLOWED
        } catch (_: SecurityException) {
            false
        }
    }

    fun checkOpUsageStats(context: Context): Boolean =
        checkOp(context, AppOpsManager.OPSTR_GET_USAGE_STATS)

    /**
     * Resolve only the screen-off session identified by the receiver's original timestamp.
     * Android 9+ supplies explicit screen-state events; older releases use the receiver time.
     */
    @Suppress("DEPRECATION")
    internal fun foregroundAtScreenOff(context: Context, triggerWall: Long): Set<String>? = try {
        if (!checkOpUsageStats(context)) null else {
            val now = System.currentTimeMillis()
            val stream = context.getSystemService<UsageStatsManager>()?.queryEvents(
                (triggerWall - ScreenOffForegroundPolicy.LOOKBACK_MS).coerceAtLeast(0L), now + 1L
            )
            if (stream == null) null else {
                val history = ArrayList<ScreenOffForegroundPolicy.Event>()
                val event = UsageEvents.Event()
                var scanned = 0
                while (stream.hasNextEvent()) {
                    if (!stream.getNextEvent(event)) break
                    // Keep the query bounded even on devices with unusually large usage histories.
                    if (++scanned > 100_000) break
                    val kind = when (event.eventType) {
                        UsageEvents.Event.MOVE_TO_FOREGROUND -> ScreenOffForegroundPolicy.Kind.RESUME
                        UsageEvents.Event.MOVE_TO_BACKGROUND -> ScreenOffForegroundPolicy.Kind.PAUSE
                        UsageEvents.Event.ACTIVITY_STOPPED -> ScreenOffForegroundPolicy.Kind.STOP
                        UsageEvents.Event.SCREEN_INTERACTIVE -> ScreenOffForegroundPolicy.Kind.SCREEN_ON
                        UsageEvents.Event.SCREEN_NON_INTERACTIVE -> ScreenOffForegroundPolicy.Kind.SCREEN_OFF
                        UsageEvents.Event.KEYGUARD_SHOWN -> ScreenOffForegroundPolicy.Kind.LOCK_SHOWN
                        UsageEvents.Event.KEYGUARD_HIDDEN -> ScreenOffForegroundPolicy.Kind.LOCK_HIDDEN
                        UsageEvents.Event.DEVICE_STARTUP, UsageEvents.Event.DEVICE_SHUTDOWN -> ScreenOffForegroundPolicy.Kind.RESET
                        else -> null
                    } ?: continue
                    history.add(ScreenOffForegroundPolicy.Event(event.timeStamp, kind, event.packageName, event.className))
                }
                if (scanned > 100_000) null else ScreenOffForegroundPolicy.resolve(history, triggerWall, HTarget.P)
            }
        }
    } catch (_: RuntimeException) {
        // Revoked permission, unavailable history or an OEM service error must not guess.
        null
    }

    fun foregroundPackage(context: Context): String? {
        val now = System.currentTimeMillis()
        return context.getSystemService<UsageStatsManager>()?.queryUsageStats(
            UsageStatsManager.INTERVAL_BEST, now - 60_000 * (HailData.autoFreezeDelay + 1), now
        )?.maxByOrNull { it.lastTimeUsed }?.packageName
    }
}
