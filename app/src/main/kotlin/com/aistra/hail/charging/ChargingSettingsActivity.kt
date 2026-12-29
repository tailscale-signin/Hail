package com.aistra.hail.charging

import android.app.PendingIntent
import android.content.Context
import android.content.ClipData
import com.aistra.hail.rog.BackgroundAccessHint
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
        var initialRange by rememberSaveable { mutableStateOf(false) }
        var inventory by remember { mutableStateOf("Hardware scan not yet run") }
        var showInventory by rememberSaveable { mutableStateOf(false) }
        val progress by ChargingRuntime.qualification.collectAsState()
        val delayed by ChargingRuntime.delayedCapture.collectAsState()
        val modeTest by ChargingRuntime.modeTest.collectAsState()
        var hold by remember { mutableStateOf(store.hold()) }
        var labelsConfirmed by remember { mutableStateOf(false) }
        var powerConfirmed by remember { mutableStateOf(false) }
        var testPort by rememberSaveable { mutableStateOf("Side USB-C") }
        var systemWide by rememberSaveable { mutableStateOf(true) }
        LaunchedEffect(progress) { if (progress.step > 0) systemWide = progress.systemWide }
        var message by remember { mutableStateOf("") }
        val snapshot by ChargingRuntime.state.collectAsState()
        val connection by ShizukuConnection.state.collectAsState()
        val scope = rememberCoroutineScope()
        val matchingGrant = grant?.let { it.fingerprint == Build.FINGERPRINT && it.uid == connection.uid &&
            (!it.endpoint.experimental || AsusGlobalModeProfile.supports(it.fingerprint)) } == true &&
            connection.ready && AsusChargingBackend.supportedDevice && connection.uid in listOf(0, 2000)
        val qualified = matchingGrant && grant?.validated == true
        LaunchedEffect(snapshot, progress, delayed, modeTest) { config = store.config(); grant = store.grant(); hold = store.hold() }
        LaunchedEffect(modeTest, connection.generation, grant, testPort) { labelsConfirmed = false; powerConfirmed = false }
        val step = if (connection.ready && progress.identity?.generation == connection.generation &&
            progress.identity?.uid == connection.uid) progress.step else 0
        LaunchedEffect(connection.generation, connection.uid, connection.ready) {
            inventory = if (!connection.ready || !AsusChargingBackend.supportedDevice)
                "Authorized ASUS shell or root Shizuku required"
            else try { ChargingRuntime.discover() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { "Hardware scan failed: " + (error.message ?: "unknown error") }
        }
        fun task(block: suspend () -> Unit) {
            if (busy || delayed.running) return
            busy = true
            scope.launch {
                try { block() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { message = error.message ?: "Charging operation failed" }
                finally { busy = false; config = store.config(); grant = store.grant(); hold = store.hold() }
            }
        }
        suspend fun save(enabled: Boolean, boost: Boolean = config.boost, immediate: Boolean = false) {
            ChargingRuntime.configure(context,
                ChargingConfig(enabled, ChargingRange(lower, upper), if (always) ChargingMode.ALWAYS else ChargingMode.RANGE, boost, boot, enabled && !always && !boost && immediate))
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
                Text(AsusChargingBackend.firmwareProfile)
                Text(when (connection.uid) {
                    0 -> "Root-backed Shizuku; hardware permissions still require qualification"
                    2000 -> "Shell-backed Shizuku; protected vendor interfaces may be denied"
                    else -> "Unsupported or unknown charging privilege"
                })
                if (!connection.ready) {
                    Button(enabled = !busy && connection.status == ShizukuConnection.Status.PERMISSION_REQUIRED,
                        onClick = { task { message = if (ShizukuConnection.requestPermission()) "Authorized" else "Permission unavailable" } }) {
                        Text("Authorize Shizuku")
                    }
                }
                Text("Backend: ${grant?.endpoint?.name ?: "Not qualified"}")
                Text(if (qualified) "Matching firmware and privilege" else if (matchingGrant && grant?.endpoint?.experimental == true)
                    "ASUS mode selector staged; supervised test and physical confirmation required"
                    else "Qualification required for this firmware and privilege")
                val battery = batteryReading
                Text("Battery: ${battery.percent ?: "?"}% · ${battery.currentMa ?: "?"} mA · ${battery.temperature ?: "?"} °C")
                Text(if (battery.wired) "Wired power connected" else "No supported wired power")
                Text(if (!config.enabled && !store.pending()) "Automation off; ASUS controls charging" else snapshot.message, style = MaterialTheme.typography.bodyLarge)
                if (store.pending()) Text("A Hail charging request may remain active. Reconnect Shizuku; use ASUS settings if restoration cannot be verified.",
                    color = MaterialTheme.colorScheme.error)
                BackgroundAccessHint(context)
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
                if (!always) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Request initial bypass above lower limit, then use normal range", Modifier.weight(1f))
                        Switch(checked = initialRange, onCheckedChange = { initialRange = it })
                    }
                }
                Button(enabled = qualified && !busy && !delayed.running, onClick = { task { save(true, false, initialRange); initialRange = false } }) {
                    Text(if (!config.enabled) "Enable smart bypass" else if (hold != null) "Resume smart bypass now"
                        else "Apply charging policy")
                }
                OutlinedButton(enabled = !busy && (config.enabled || store.pending()),
                    onClick = { task { save(false, false) } }) { Text("Disable and restore ASUS charging") }
                OutlinedButton(enabled = !busy && config.enabled && qualified,
                    onClick = { task { save(true, !config.boost) } }) {
                    Text(if (config.boost) "Cancel one-time charge" else "Charge to 100% once (subject to ASUS limits)")
                }
                HorizontalDivider()
                Text("Hardware qualification", style = MaterialTheme.typography.titleLarge)
                if (connection.ready && AsusChargingBackend.supportedDevice && !matchingGrant &&
                    AsusGlobalModeProfile.supports(Build.FINGERPRINT)) {
                    Text("Your firmware matches the recorded AI2501 captures: 0 is normal charging and 1 is bypass. Use them to skip the three manual captures. The supervised test must still pass before automation unlocks.")
                    Button(enabled = !busy && !delayed.running && !config.enabled && !store.pending(),
                        onClick = { task { message = ChargingRuntime.stageRecordedProfile(context) } }) {
                        Text("Use recorded AI2501 profile")
                    }
                }
                Text("Keep wired power and 25–85% charge. Use ASUS Settings → Battery → Charging mode while plugged in. Select normal charging, capture OFF; select bypass, capture ON; restore normal charging, capture OFF. Disable other charging automation first.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (systemWide) "System-wide qualification" else "Game Genie comparison only", Modifier.weight(1f))
                    Switch(checked = systemWide, enabled = !busy && !delayed.running && step == 0 && !config.enabled && !store.pending(), onCheckedChange = { systemWide = it })
                }
                Text(if (systemWide) "Only system-wide captures may authorize global automation. Use the native bypass mode, not smart or scheduled charging." else "Game Genie can behave differently from system settings. This route collects evidence only and does not authorize global automation.")
                Text("Qualification: ${step + 1} / 3. Captures survive tab changes in this process; a changed Shizuku session or process restart requires a new capture sequence.")
                val savedEvidence = store.qualificationReport()
                Text(if (progress.evidence == "No qualification captures") savedEvidence else progress.evidence)
                HorizontalDivider()
                if (matchingGrant && grant?.endpoint?.experimental == true && !qualified) {
                    Text("Supervised ASUS mode selector test", style = MaterialTheme.typography.titleMedium)
                    Text("Native OFF raw=${grant?.endpoint?.raw(0)}; ON raw=${grant?.endpoint?.raw(1)}. The reported current may contradict the captured labels. Verify you selected normal charging, not smart bypass, for OFF. If reversed, restart qualification before testing.")
                    Text("The test first requires three normal charging readings of at least 100 mA, then changes only the captured ASUS global selector and samples current for up to 40 seconds. Three consecutive bypass readings must be within ±50 mA to unlock manual confirmation. Stay below your ASUS charge limit, because charging stops there. The original selector is restored even if the test fails. This is a conservative telemetry gate, not electrical proof. Keep the same charger, port, load and Shizuku session. If restoration fails, restore normal charging in ASUS settings.")
                    Text("Record the physical USB-C port used for this test. Android may not expose the port identity.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Side USB-C", "Bottom USB-C").forEach { port ->
                            FilterChip(selected = testPort == port, enabled = !busy,
                                onClick = { testPort = port }, label = { Text(port) })
                        }
                    }
                    OutlinedButton(enabled = !busy && !delayed.running && !config.enabled && !store.pending(),
                        onClick = { task { message = ChargingRuntime.testGlobalMode(context, testPort) } }) {
                        Text("Test ASUS selector and restore")
                    }
                    Text(modeTest.report)
                    if (modeTest.passed) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("I verified the native normal and bypass labels during the test", Modifier.weight(1f))
                            Checkbox(checked = labelsConfirmed, onCheckedChange = { labelsConfirmed = it })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("I measured physical bypass under comparable load; readback alone is not proof", Modifier.weight(1f))
                            Checkbox(checked = powerConfirmed, onCheckedChange = { powerConfirmed = it })
                        }
                        Button(enabled = !busy && labelsConfirmed && powerConfirmed && !store.pending(),
                            onClick = { task { ChargingRuntime.confirmGlobalMode(context, testPort); message = "Experimental ASUS selector authorized" } }) {
                            Text("Authorize experimental automation")
                        }
                    }
                    HorizontalDivider()
                }
                Text("Hardware diagnostics", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(enabled = !busy && connection.ready && AsusChargingBackend.supportedDevice,
                    onClick = { task { inventory = ChargingRuntime.discover(); showInventory = true } }) {
                    Text("Refresh read-only hardware scan")
                }
                TextButton(onClick = { showInventory = !showInventory }) {
                    Text(if (showInventory) "Hide hardware inventory" else "Show hardware inventory")
                }
                if (showInventory) Text(inventory, style = MaterialTheme.typography.bodySmall)
                Text("Power supply/port telemetry is a capability hint, not a verified USB power path. Use an external meter for physical verification.")
                val reference = remember(context) {
                    runCatching { context.assets.open("rog/ai2501-charging-capture.txt").bufferedReader().use { it.readText() } }.getOrNull()
                }
                var showReference by remember { mutableStateOf(false) }
                if (reference != null) {
                    Text("AI2501 charging capture reference", style = MaterialTheme.typography.titleMedium)
                    Text("Supplied firmware .96 capture: global selector changed 0 → 1, pass_through stayed 1, and ASUS sysfs was inaccessible. Restored OFF and supervised testing were not recorded. The current readings alone do not establish bypass.",
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { showReference = !showReference }) {
                        Text(if (showReference) "Hide charging reference" else "Show charging reference")
                    }
                    if (showReference) {
                        Text(reference, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = {
                            requireNotNull(context.getSystemService(ClipboardManager::class.java))
                                .setPrimaryClip(ClipData.newPlainText("Charging capture reference", reference))
                        }) { Text("Copy charging reference") }
                    }
                }
                OutlinedButton(onClick = {
                    val intent = Intent("android.intent.action.POWER_USAGE_SUMMARY")
                    try { context.startActivity(intent) } catch (_: android.content.ActivityNotFoundException) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    catch (_: SecurityException) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                }) { Text("Open battery settings → Charging mode") }
                val steps = listOf("Capture normal charging (OFF)", "Capture ASUS bypass (ON)", "Capture restored charging (OFF)")
                Button(enabled = !busy && !delayed.running && !config.enabled && !store.pending() && connection.ready && AsusChargingBackend.supportedDevice,
                    onClick = { task { message = ChargingRuntime.capture(context, step, systemWide = systemWide) } }) {
                    Text(steps[step])
                }
                OutlinedButton(enabled = !busy && !delayed.running && !config.enabled && !store.pending() &&
                    connection.ready && AsusChargingBackend.supportedDevice,
                    onClick = { ChargingRuntime.scheduleCapture(context, step, systemWide) }) {
                    Text("Delayed " + listOf("OFF", "ON", "restored OFF")[step] + " capture (20 seconds)")
                }
                Text("If native bypass resets when you return to Hail, use delayed capture. Switch to the selected native control, set the indicated mode and remain there until capture completes. Keep the display on; Android may suspend or kill a background process. On AI2501 firmware .96 an unchanged ON capture is rejected immediately, retaining the OFF baseline. A successful ON still requires restored OFF and supervised testing.")
                if (delayed.message.isNotEmpty()) Text(delayed.message)
                if (delayed.running) TextButton(onClick = { ChargingRuntime.cancelCapture() }) { Text("Cancel delayed capture") }
                TextButton(enabled = !busy && !delayed.running && !config.enabled && !store.pending(), onClick = { task { ChargingRuntime.resetQualification(context); message = "Qualification restarted" } }) { Text("Restart qualification") }
                if (message.isNotEmpty()) Text(message)
                if (busy || delayed.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("If the ASUS native setting cannot be observed, automatic hardware control stays disabled. Use Battery Care / Game Genie manually. Shizuku with root is supported when separately qualified.")
                OutlinedButton(onClick = {
                    val text = "Hail charging\nModel: ${Build.MODEL}\nFirmware: ${Build.FINGERPRINT}\nBackend: ${grant?.endpoint}\nShizuku: ${connection.status}/${connection.uid}\nBattery: $battery\nPolicy: $config\nPending: ${store.pending()}\nSession pause: ${hold?.name ?: "none"}\nState: ${snapshot.message}\nProfile: ${AsusChargingBackend.firmwareProfile}\nQualified for current identity: $qualified\nCapture evidence: ${store.qualificationReport()}\nLast operation: $message\nMode test: ${modeTest.report}\nDelayed capture: ${delayed.message}\nHardware inventory:\n$inventory"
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

