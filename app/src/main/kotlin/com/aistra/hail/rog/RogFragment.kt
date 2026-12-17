package com.aistra.hail.rog

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.BatteryManager
import android.content.IntentFilter
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.aistra.hail.R
import com.aistra.hail.charging.BatteryReading
import com.aistra.hail.charging.ChargingScreen
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.theme.AppTheme
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class RogFragment : MainFragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            if (!RogDevice.isAsus) return@apply
            setContent {
                AppTheme {
                    val context = requireContext()
                    val owner = viewLifecycleOwner
                    RogScreen(context, owner) { destination ->
                        findNavController().navigate(destination)
                    }
                }
            }
        }

    override fun onResume() {
        super.onResume()
        if (!RogDevice.isAsus) {
            findNavController().popBackStack(R.id.nav_home, false)
            return
        }
        ShizukuConnection.refreshAsync()
    }
}

private data class RogSample(
    val battery: BatteryReading,
    val thermal: String,
    val powerSaver: Boolean?,
    val cpu: String,
    val gpu: String,
    val refresh: Float?,
    val supportedRates: List<Float>,
    val voltageMv: Int?,
    val remainingMah: Int?
)

private fun frequency(path: String): Long? = runCatching {
    File(path).bufferedReader().use { it.readLine()?.trim()?.toLongOrNull() }
}.getOrNull()?.takeIf { it > 0 }

@Suppress("DEPRECATION")
private fun displayRefresh(context: Context): Float? = runCatching {
    val manager = context.getSystemService(WindowManager::class.java)
    manager?.defaultDisplay?.refreshRate
}.getOrNull()

@Suppress("DEPRECATION")
private fun supportedRefreshRates(context: Context): List<Float> = runCatching {
    context.getSystemService(WindowManager::class.java)?.defaultDisplay?.supportedModes
        ?.map { it.refreshRate }?.distinct()?.sorted().orEmpty()
}.getOrDefault(emptyList())

private fun sample(context: Context, refresh: Float?, rates: List<Float>): RogSample {
    val power = context.getSystemService(PowerManager::class.java)
    val thermal = if (Build.VERSION.SDK_INT >= 29) when (power?.currentThermalStatus) {
        PowerManager.THERMAL_STATUS_NONE -> "Normal"
        PowerManager.THERMAL_STATUS_LIGHT -> "Light"
        PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
        PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
        PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
        else -> "Unavailable"
    } else "Unavailable"
    val cores = (0..31).mapNotNull { core ->
        frequency("/sys/devices/system/cpu/cpu$core/cpufreq/scaling_cur_freq")?.let { core to it }
    }
    val gpu = frequency("/sys/class/kgsl/kgsl-3d0/gpuclk")
        ?: frequency("/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq")
    val voltage = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
    val remaining = context.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 }?.div(1000)
    return RogSample(
        BatteryReading.read(context), thermal, power?.isPowerSaveMode,
        if (cores.isEmpty()) "Not readable" else cores.joinToString(" · ") { (core, khz) -> "CPU$core: ${khz / 1000} MHz" },
        gpu?.let { "${it / 1_000_000} MHz" } ?: "Not readable",
        refresh, rates, voltage, remaining
    )
}

@Composable
private fun RogScreen(context: Context, owner: LifecycleOwner, navigate: (Int) -> Unit) {
    var latest by remember { mutableStateOf<RogSample?>(null) }
    var history by remember { mutableStateOf(emptyList<BatteryReading>()) }
    var status by remember { mutableStateOf("") }
    val initial = remember { BatteryReading.read(context) }
    val connection by ShizukuConnection.state.collectAsState()
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val rate = displayRefresh(context)
                val rates = supportedRefreshRates(context)
                val next = withContext(Dispatchers.IO) { sample(context.applicationContext, rate, rates) }
                latest = next
                history = (history + next.battery).takeLast(30)
                delay(10_000)
            }
        }
    }
    fun open(intent: Intent) {
        status = if (runCatching { context.startActivity(intent) }.isSuccess) ""
            else "This native control is not available on this device."
    }
    fun native(vararg packages: String) {
        val intent = packages.firstNotNullOfOrNull { pkg ->
            runCatching { context.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
        }
        if (intent != null) open(intent) else status = "No launchable ASUS utility was detected. Use ASUS system settings."
    }
    ChargingScreen(context, latest?.battery ?: initial) {
        val s = latest
        Text("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
        Text("Hardware controls depend on firmware, model and permissions. Unverified controls are never written.")
        Text("Live hardware diagnostics", style = MaterialTheme.typography.titleLarge)
        Text("Thermal state: ${s?.thermal ?: "Reading…"}")
        Text("Power saver: ${s?.powerSaver?.let { if (it) "On" else "Off" } ?: "Unknown"}")
        Text("Display: ${s?.refresh?.let { String.format(Locale.US, "%.1f Hz", it) } ?: "Unknown"}")
        if (s?.supportedRates?.isNotEmpty() == true) Text("Supported display modes: " + s.supportedRates.joinToString { String.format(Locale.US, "%.1f Hz", it) })
        Text("CPU: ${s?.cpu ?: "Reading…"}")
        Text("GPU: ${s?.gpu ?: "Reading…"}")
        Text("Shizuku: ${connection.status.name}")
        val temperatures = history.mapNotNull { it.temperature }
        val currents = history.mapNotNull { it.currentMa }
        val battery = s?.battery ?: initial
        val chargingStatus = when (battery.status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
            BatteryManager.BATTERY_STATUS_FULL -> "Full"
            else -> "Unknown"
        }
        Text("Battery status: $chargingStatus · ${battery.percent ?: "?"}%")
        Text("Battery current: ${battery.currentMa ?: "?"} mA (not charger input power)")
        Text("Battery voltage: ${s?.voltageMv ?: "?"} mV")
        Text("Remaining charge: ${s?.remainingMah ?: "?"} mAh (not rated capacity)")
        Text("Temperature: ${battery.temperature ?: "?"} °C")
        Text("Session history: ${history.size}/30 samples, every 10 seconds while visible")
        if (temperatures.isNotEmpty()) Text("Temperature range: ${temperatures.minOrNull()}–${temperatures.maxOrNull()} °C")
        if (currents.isNotEmpty()) Text("Average signed battery current: ${currents.average().toInt()} mA")
        OutlinedButton(onClick = { history = emptyList() }) { Text("Clear session history") }
        HorizontalDivider()
        RogPowerPanel(context, s?.powerSaver, owner)
        HorizontalDivider()
        Text("Display & performance", style = MaterialTheme.typography.titleLarge)
        Text("Refresh rate and ASUS-specific profiles are managed by native settings. Android background restrictions are available separately; CPU/GPU writes are not qualified.")
        OutlinedButton(onClick = { open(Intent(Settings.ACTION_DISPLAY_SETTINGS)) }) { Text("Refresh rate / display settings") }
        OutlinedButton(onClick = { open(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }) { Text("Power saver / battery settings") }
        OutlinedButton(onClick = { open(Intent(Settings.ACTION_APPLICATION_SETTINGS)) }) { Text("Per-app power / background settings") }
        OutlinedButton(onClick = { navigate(R.id.nav_apps) }) { Text("Manage or freeze apps in Hail") }
        HorizontalDivider()
        Text("Gaming & accessories", style = MaterialTheme.typography.titleLarge)
        Text("Open installed ASUS utilities for X Mode, Game Genie, AirTrigger, AniMe Vision, RGB and AeroActive Cooler. Direct control is not verified.")
        OutlinedButton(onClick = { native("com.asus.gamecenter", "com.asus.armourycrate") }) { Text("Open Armoury Crate / X Mode") }
        OutlinedButton(onClick = { native("com.asus.gamegenie", "com.asus.gamecenter") }) { Text("Open Game Genie / gaming settings") }
        OutlinedButton(onClick = { native("com.asus.gamecenter", "com.asus.armourycrate") }) { Text("AirTrigger, lighting & cooler settings") }
        OutlinedButton(onClick = { native("com.asus.mobilemanager") }) { Text("Open ASUS Mobile Manager") }
        if (status.isNotEmpty()) Text(status)
        HorizontalDivider()
        RogDiscoveryPanel(context)
        HorizontalDivider()
        com.aistra.hail.rog.anime.AnimeStudio(context, owner)
    }
}

