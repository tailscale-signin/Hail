package com.aistra.hail.rog

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

private fun batteryOptimized(context: Context): Boolean = runCatching {
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == false
}.getOrDefault(false)

/**
 * Android refuses to restart an optimized app's monitor from the background, and it holds back
 * recovery work while Battery Saver is on. Only the user can change this, in Android's own settings.
 */
@Composable
internal fun BackgroundAccessHint(context: Context) {
    var optimized by remember { mutableStateOf(batteryOptimized(context)) }
    LifecycleResumeEffect(context) {
        optimized = batteryOptimized(context)
        onPauseOrDispose { }
    }
    if (!optimized) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Android may stop Hail in the background", color = RogAmber, style = MaterialTheme.typography.titleSmall)
        Text("Power and charging control then waits until you open Hail. Find Hail in the list and choose " +
            "“Don’t optimize”. Also allow Hail in Mobile Manager → Auto-start manager if it is listed.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = {
            val intents = listOf(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            intents.any { intent -> runCatching { context.startActivity(intent) }.isSuccess }
        }) { Text("Open battery optimization") }
    }
}
