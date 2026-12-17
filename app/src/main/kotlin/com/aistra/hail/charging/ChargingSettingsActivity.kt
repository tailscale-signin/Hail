package com.aistra.hail.charging

import android.app.PendingIntent
import android.content.Context
import android.content.ClipData
import com.aistra.hail.rog.RogDevice
import com.aistra.hail.ui.main.MainActivity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class ChargingSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Existing notification and tile PendingIntents remain valid after the upgrade.
        // Route via MainActivity so the ASUS tab inherits Hail's biometric/content guard.
        if (RogDevice.isAsus) startActivity(Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_ASUS_ROG, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}

@Composable
internal fun ChargingScreen(context: Context, batteryReading: BatteryReading, dashboard: @Composable () -> Unit) {
        val store = remember(context) { ChargingStore(context) }
        var config by remember { mutableStateOf(store.config()) }
        var grant by remember { mutableStateOf(store.grant()) }
        var lower by rememberSaveable { mutableIntStateOf(config.range.lower) }
        var upper by rememberSaveable { mutableIntStateOf(config.range.upper) }
        var always by rememberSaveable { mutableStateOf(config.mode == ChargingMode.ALWAYS) }
        var boot by rememberSaveable { mutableStateOf(config.boot) }
        var busy by remember { mutableStateOf(false) }
        var step by rememberSaveable { mutableIntStateOf(0) }
        var message by remember { mutableStateOf("") }
        val snapshot by ChargingRuntime.state.collectAsState()
        val connection by ShizukuConnection.state.collectAsState()
        val scope = rememberCoroutineScope()
        val qualified = grant?.let { it.fingerprint == Build.FINGERPRINT && it.uid == connection.uid } == true &&
            connection.ready && AsusChargingBackend.supportedDevice
        LaunchedEffect(snapshot) { config = store.config(); grant = store.grant() }
        LaunchedEffect(connection.generation, connection.uid, connection.ready) { if (!connection.ready) step = 0 }
        fun task(block: suspend () -> Unit) {
            if (busy) return
            busy = true
            scope.launch {
                try { block() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { message = error.message ?: "Charging operation failed" }
                finally { busy = false; config = store.config(); grant = store.grant() }
            }
        }
        suspend fun save(enabled: Boolean, boost: Boolean = config.boost) {
            ChargingRuntime.configure(context,
                ChargingConfig(enabled, ChargingRange(lower, upper), if (always) ChargingMode.ALWAYS else ChargingMode.RANGE, boost, boot))
            if (enabled || store.pending() || config.enabled) {
                if (!ChargingMonitorService.start(context)) {
                    ChargingRuntime.configure(context, store.config().copy(enabled = false))
                    message = "Android refused monitor startup. Open Hail again to recover pending changes."
                } else message = "Policy saved; awaiting hardware observation"
            } else message = "Automation disabled"
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("ASUS ROG", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.headlineMedium)
                Text("Battery protection", style = MaterialTheme.typography.titleLarge)
                Text("Smart bypass charging", style = MaterialTheme.typography.titleLarge)
                Text("Use a qualified ASUS native charging request. This is not a guarantee of electrical bypass.")
                Text(if (AsusChargingBackend.supportedDevice) "ASUS AI2501 detected" else "Unsupported device or Android user — read-only")
                Text("Shizuku: ${connection.status.name} · ${connection.uid ?: "unknown UID"}")
                if (!connection.ready) {
                    Button(enabled = !busy && connection.status == ShizukuConnection.Status.PERMISSION_REQUIRED,
                        onClick = { task { message = if (ShizukuConnection.requestPermission()) "Authorized" else "Permission unavailable" } }) {
                        Text("Authorize Shizuku")
                    }
                }
                Text("Backend: ${grant?.endpoint?.name ?: "Not qualified"}")
                Text(if (qualified) "Matching firmware and privilege" else "Qualification required for this firmware and privilege")
                val battery = batteryReading
                Text("Battery: ${battery.percent ?: "?"}% · ${battery.currentMa ?: "?"} mA · ${battery.temperature ?: "?"} °C")
                Text(if (battery.wired) "Wired power connected" else "No supported wired power")
                Text(snapshot.message, style = MaterialTheme.typography.bodyLarge)
                if (store.pending()) Text("A Hail charging request may remain active. Reconnect Shizuku; use ASUS settings if restoration cannot be verified.",
                    color = MaterialTheme.colorScheme.error)
                HorizontalDivider()
                Text("Charging range: $lower%–$upper%", style = MaterialTheme.typography.titleMedium)
                Text("Resume charging at $lower%")
                Slider(value = lower.toFloat(), onValueChange = { lower = it.roundToInt().coerceAtMost(upper - 5) }, valueRange = 20f..90f, steps = 69)
                Text("Request bypass at $upper%")
                Slider(value = upper.toFloat(), onValueChange = { upper = it.roundToInt().coerceAtLeast(lower + 5) }, valueRange = 25f..100f, steps = 74)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { lower = 40; upper = 60 }) { Text("40–60%") }
                    OutlinedButton(onClick = { lower = 60; upper = 80 }) { Text("60–80%") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Always bypass above lower limit", Modifier.weight(1f))
                    Switch(checked = always, onCheckedChange = { always = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Resume monitor after reboot", Modifier.weight(1f))
                    Switch(checked = boot, onCheckedChange = { boot = it })
                }
                Button(enabled = qualified && !busy, onClick = { task { save(true, false) } }) {
                    Text(if (config.enabled) "Apply charging policy" else "Enable smart bypass")
                }
                OutlinedButton(enabled = !busy && (config.enabled || store.pending()),
                    onClick = { task { save(false, false) } }) { Text("Disable and restore ASUS charging") }
                OutlinedButton(enabled = !busy && config.enabled && qualified,
                    onClick = { task { save(true, !config.boost) } }) {
                    Text(if (config.boost) "Cancel one-time charge" else "Charge to 100% once (subject to ASUS limits)")
                }
                HorizontalDivider()
                Text("Hardware qualification", style = MaterialTheme.typography.titleLarge)
                Text("With wired power and 25–85% battery, manually turn ASUS bypass OFF, ON, then OFF. Capture each state after changing it. Disable other charging automation first. No commands are written during discovery.")
                OutlinedButton(onClick = {
                    val intent = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
                    try { context.startActivity(intent) } catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                }) { Text("Open Android battery settings") }
                val steps = listOf("Capture normal charging (OFF)", "Capture ASUS bypass (ON)", "Capture restored charging (OFF)")
                Button(enabled = !busy && !config.enabled && !store.pending() && connection.ready && AsusChargingBackend.supportedDevice,
                    onClick = { task { message = ChargingRuntime.capture(context, step); step = (step + 1) % 3 } }) {
                    Text(steps[step])
                }
                TextButton(enabled = !busy, onClick = { step = 0; message = "Qualification restarted" }) { Text("Restart qualification") }
                if (message.isNotEmpty()) Text(message)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("If the ASUS native setting cannot be observed, automatic hardware control stays disabled. Use Battery Care / Game Genie manually. Shizuku with root is supported when separately qualified.")
                OutlinedButton(onClick = {
                    val text = "Hail charging\nModel: ${Build.MODEL}\nFirmware: ${Build.FINGERPRINT}\nBackend: ${grant?.endpoint}\nShizuku: ${connection.status}/${connection.uid}\nBattery: $battery\nPolicy: $config\nPending: ${store.pending()}\nState: ${snapshot.message}"
                    requireNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText("Charging diagnostics", text))
                    message = "Local diagnostics copied"
                }) { Text("Copy charging diagnostics") }
                HorizontalDivider()
                dashboard()
            }
        }
}

class ChargingTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (!RogDevice.isAsus) Tile.STATE_UNAVAILABLE
                else if (ChargingStore(this@ChargingTileService).config().enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) subtitle = "Open charging controls"
            updateTile()
        }
    }
    override fun onClick() {
        super.onClick()
        if (!RogDevice.isAsus) return
        val intent = Intent(this, ChargingSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34)
            startActivityAndCollapse(PendingIntent.getActivity(this, 802, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else @Suppress("DEPRECATION") startActivityAndCollapse(intent)
    }
}
