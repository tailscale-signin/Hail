package com.aistra.hail.rog

import com.aistra.hail.ui.HailSlider
import kotlin.math.roundToInt
import android.app.ActivityManager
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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.aistra.hail.ui.main.MainActivity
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
                    RogConsoleTheme { RogScreen(context, owner, requireActivity() as MainActivity) { destination ->
                        findNavController().navigate(destination)
                    } }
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

private const val HISTORY_LIMIT = 90

private data class RogSample(
    val battery: BatteryReading,
    val thermal: String,
    val powerSaver: Boolean?,
    val cpu: String,
    val gpu: String,
    val refresh: Float?,
    val supportedRates: List<Float>,
    val voltageMv: Int?,
    val remainingMah: Int?,
    val cpuPeakMhz: Long?,
    val gpuMhz: Long?,
    val memoryUsedPercent: Int?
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
    val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }
    val used = if (memory.totalMem > 0) ((memory.totalMem - memory.availMem).toDouble() / memory.totalMem * 100).toInt().coerceIn(0, 100) else null
    return RogSample(
        BatteryReading.read(context), thermal, power?.isPowerSaveMode,
        if (cores.isEmpty()) "Not readable" else cores.joinToString(" · ") { (core, khz) -> "CPU$core: ${khz / 1000} MHz" },
        gpu?.let { "${it / 1_000_000} MHz" } ?: "Not readable",
        refresh, rates, voltage, remaining, cores.maxOfOrNull { it.second }?.div(1000), gpu?.div(1_000_000), used
    )
}

@Composable
private fun RogScreen(context: Context, owner: LifecycleOwner, activity: MainActivity, navigate: (Int) -> Unit) {
    var latest by remember { mutableStateOf<RogSample?>(null) }
    var history by remember { mutableStateOf(emptyList<RogSample>()) }
    var status by remember { mutableStateOf("") }
    val initial = remember { BatteryReading.read(context) }
    val connection by ShizukuConnection.state.collectAsState()
    var page by rememberSaveable { mutableIntStateOf(0) }
    var nativeMode by remember(connection.generation, connection.uid) { mutableStateOf<String?>(null) }
    val openBattery by activity.rogBatteryDestination.collectAsState()
    LaunchedEffect(openBattery) {
        if (openBattery) { page = 1; activity.rogBatteryDestination.value = false }
    }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val rate = displayRefresh(context)
                val rates = supportedRefreshRates(context)
                val next = withContext(Dispatchers.IO) {
                    val local = sample(context.applicationContext, rate, rates)
                    if (local.cpuPeakMhz != null && local.gpuMhz != null) local else {
                        val privileged = try { RogTelemetry.read() }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                        local.copy(cpuPeakMhz = local.cpuPeakMhz ?: privileged?.cpuMhz,
                            gpuMhz = local.gpuMhz ?: privileged?.gpuMhz)
                    }
                }
                latest = next
                history = (history + next).takeLast(HISTORY_LIMIT)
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
    val s = latest
    val battery = s?.battery ?: initial
    val labels = listOf("Console", "Battery", "Gear", "Diagnostics")
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            RogConsoleHeader(Build.MODEL, connection.ready, connection.status.name)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                labels.forEachIndexed { index, label ->
                    FilterChip(selected = page == index, onClick = { page = index }, label = { Text(label) })
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            // Dispose the outgoing page immediately. Keeping it alive for a crossfade
            // would leave hardware monitors running. Compose respects system motion scale.
            key(page) {
                val opacity = remember { Animatable(0f) }
                LaunchedEffect(Unit) { opacity.animateTo(1f, tween(160)) }
                Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer { alpha = opacity.value }) {
                    if (page == 1) ChargingScreen(context, battery) {}
                    else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        when (page) {
                            0 -> {
                                RogUnifiedSummary(context, s?.powerSaver, nativeMode) { page = it }
                                RogPowerPanel(context, s?.powerSaver, owner) { nativeMode = it }
                                RogSectionTitle("SYSTEM MONITOR", "Live device telemetry · 10 s sample interval")
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    RogMetric("CPU", s?.cpuPeakMhz?.let { "$it MHz" } ?: "—", "Highest observed core clock", RogCyan, Modifier.weight(1f))
                                    RogMetric("GPU", s?.gpuMhz?.let { "$it MHz" } ?: "—", "Reported GPU clock", RogRed, Modifier.weight(1f))
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    RogMetric("BATTERY", battery.percent?.let { "$it%" } ?: "—", "${battery.temperature ?: "?"} °C · ${if (battery.wired) "wired" else "unplugged"}", RogGreen, Modifier.weight(1f), battery.percent)
                                    RogMetric("MEMORY", s?.memoryUsedPercent?.let { "$it%" } ?: "—", "System RAM used", RogCyan, Modifier.weight(1f), s?.memoryUsedPercent)
                                }
                                RogMetric("THERMAL MONITOR", s?.thermal ?: "Reading…",
                                    "Battery temperature: ${battery.temperature ?: "Unknown"} °C · Display: ${s?.refresh?.let { String.format(Locale.US, "%.1f Hz", it) } ?: "Unknown"}", RogAmber)
                                RogConsoleCard {
                                    RogTelemetryHistory(history) { history = emptyList() }
                                }
                                RogSectionTitle("CPU / GPU TUNING", "Device-supported frequency capabilities")
                                RogConsoleCard { RogClockPanel(context) { native("com.asus.gamecenter", "com.asus.armourycrate") } }
                                RogConsoleCard {
                                    Text("Display & app control", style = MaterialTheme.typography.titleMedium)
                                    OutlinedButton(onClick = { open(Intent(Settings.ACTION_DISPLAY_SETTINGS)) }) { Text("Refresh rate / display settings") }
                                    OutlinedButton(onClick = { navigate(R.id.nav_apps) }) { Text("Manage apps in Hail") }
                                    Text("Long-press an app on Home or Apps, or select several on Home and tap Battery Saver.")
                                }
                            }
                            2 -> {
                                RogSectionTitle("GEAR & LIGHTING", "Native ASUS accessories and gaming tools")
                                RogConsoleCard {
                                    Button(onClick = { native("com.asus.gamecenter", "com.asus.armourycrate") }) { Text("Open Armoury Crate / scenario profiles") }
                                    OutlinedButton(onClick = { native("com.asus.gamewidget", "com.asus.gamecenter") }) { Text("Game Genie / gaming settings") }
                                    OutlinedButton(onClick = { native("com.asus.gamecenter", "com.asus.armourycrate") }) { Text("AirTrigger, RGB & AeroActive Cooler") }
                                    OutlinedButton(onClick = { native("com.asus.mobilemanager") }) { Text("ASUS Mobile Manager") }
                                }
                                RogConsoleCard { com.aistra.hail.rog.anime.AnimeStudio(context, owner) }
                            }
                            else -> {
                                RogSectionTitle("HARDWARE DIAGNOSTICS", "Device readings · updated every 10 seconds")
                                RogConsoleCard {
                                    Text("CPU cores: ${s?.cpu ?: "Reading…"}")
                                    Text("GPU: ${s?.gpu ?: "Reading…"}")
                                    Text("Supported refresh rates: " + (s?.supportedRates?.joinToString { String.format(Locale.US, "%.1f Hz", it) } ?: "Unknown"))
                                    Text("Battery: ${battery.percent ?: "?"}% · ${battery.currentMa ?: "?"} mA · ${battery.temperature ?: "?"} °C")
                                    Text("Battery voltage: ${s?.voltageMv ?: "?"} mV; remaining charge: ${s?.remainingMah ?: "?"} mAh")
                                    Text("Thermal status: ${s?.thermal ?: "Unknown"}")
                                    Text("Current is battery current, not USB input power.")
                                    RogTrend("BATTERY CURRENT (mA)", history.map { it.battery.currentMa?.toFloat() }, RogCyan)
                                    RogTrend("BATTERY TEMPERATURE (°C)", history.map { it.battery.temperature }, RogAmber)
                                    Text("Session history: ${history.size}/$HISTORY_LIMIT samples")
                                    OutlinedButton(onClick = { history = emptyList() }) { Text("Clear session history") }
                                }
                                RogConsoleCard {
                                    OutlinedButton(onClick = {
                                        com.aistra.hail.firewall.ui.HybridFirewallActivity.open(context)
                                    }) { Text("ASUS firewall diagnostics") }
                                }
                                RogConsoleCard { RogDiscoveryPanel(context) }
                            }
                        }
                        if (status.isNotEmpty()) Text(status)
                    }
                }
            }
        }
    }
}


@Composable
private fun RogUnifiedSummary(context: Context, saver: Boolean?, mode: String?, navigate: (Int) -> Unit) {
    val power by com.aistra.hail.rog.power.BatterySaverRuntime.state.collectAsState()
    val charging by com.aistra.hail.charging.ChargingRuntime.state.collectAsState()
    RogSectionTitle("UNIFIED POWER", "Live device state and Hail policies")
    RogConsoleCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RogMetric("ASUS PROFILE", mode ?: "Unknown", "Native selector", RogCyan, Modifier.weight(1f))
            RogMetric("ANDROID SAVER", when (saver) { true -> "On"; false -> "Off"; null -> "Unknown" },
                "Device state", RogGreen, Modifier.weight(1f))
        }
        HorizontalDivider()
        Text(if (power.global) "Global saving enabled" else "Per-app saving",
            style = MaterialTheme.typography.titleMedium)
        Text("${power.apps.count { it.enabled }} managed apps · ${power.display.name.lowercase()} display policy",
            style = MaterialTheme.typography.bodySmall)
        Text("Foreground · ${power.foreground ?: "None detected"}", style = MaterialTheme.typography.bodySmall)
        Text("Charging · ${charging.message}", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { navigate(1) }) { Text("Charging") }
            OutlinedButton(onClick = { com.aistra.hail.firewall.ui.HybridFirewallActivity.open(context) }) {
                Text("Firewall")
            }
        }
    }
}

@Composable
private fun RogTelemetryHistory(history: List<RogSample>, clear: () -> Unit) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var position by remember { mutableFloatStateOf(1f) }
    val labels = listOf("CPU", "GPU", "Memory", "Battery")
    val colors = listOf(RogCyan, RogRed, RogCyan, RogGreen)
    val units = listOf("MHz", "MHz", "%", "%")
    val values = history.map { sample ->
        when (selected) {
            0 -> sample.cpuPeakMhz?.toFloat()
            1 -> sample.gpuMhz?.toFloat()
            2 -> sample.memoryUsedPercent?.toFloat()
            else -> sample.battery.percent?.toFloat()
        }
    }
    val index = (position * (values.size - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, (values.size - 1).coerceAtLeast(0))
    RogSectionTitle("RESOURCE HISTORY", "Up to 15 minutes · 10 s samples")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i, label ->
            FilterChip(selected = selected == i, onClick = { selected = i; position = 1f }, label = { Text(label) })
        }
    }
    RogTrend(labels[selected].uppercase(), values, colors[selected], index)
    if (values.size >= 2) {
        HailSlider(label = "${labels[selected]} history sample", value = position,
            onValueChange = { position = it }, valueRange = 0f..1f, steps = values.size - 2)
    }
    val reading = values.getOrNull(index)?.toInt()?.let { "$it ${units[selected]}" } ?: "Unavailable"
    Text(if (values.isEmpty()) "Waiting for the first sample" else "Sample ${index + 1}/${values.size} · $reading",
        style = MaterialTheme.typography.bodySmall)
    TextButton(enabled = values.isNotEmpty(), onClick = { position = 1f; clear() }) { Text("Clear history") }
}
