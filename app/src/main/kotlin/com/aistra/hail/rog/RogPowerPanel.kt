package com.aistra.hail.rog

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.aistra.hail.utils.ShizukuConnection
import com.aistra.hail.rog.power.BatterySaverRuntime
import com.aistra.hail.rog.power.AsusModeController
import com.aistra.hail.rog.power.AsusModeTrace
import com.aistra.hail.rog.power.DisplaySaving
import com.aistra.hail.rog.power.UnifiedPowerEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun RogPowerPanel(context: Context, powerSaver: Boolean?, owner: LifecycleOwner) {
    val connection by ShizukuConnection.state.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var captured by remember(connection.generation, connection.uid) {
        mutableStateOf<Map<String, Map<String, String>>>(emptyMap())
    }
    var tileEvidence by remember(connection.generation, connection.uid) { mutableStateOf("") }
    var nativeState by remember(connection.generation, connection.uid) { mutableStateOf<RogPowerControls.NativeModeState?>(null) }
    var observedSaver by remember(powerSaver) { mutableStateOf(powerSaver) }
    var confirmQualification by remember { mutableStateOf(false) }
    var nativeVerification by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    var nativeAutomatic by remember(connection.generation, connection.uid) {
        mutableStateOf(UnifiedPowerEngine.nativeAutomatic(context))
    }
    var nativeQualified by remember(connection.generation, connection.uid) {
        mutableStateOf(UnifiedPowerEngine.nativeQualified(context))
    }
    fun task(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { result = error.message ?: "Power control unavailable" }
            finally {
                observedSaver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode
                busy = false
            }
        }
    }
    LaunchedEffect(owner, connection.generation, connection.uid, connection.ready) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Observe external OEM changes only while the panel is resumed.
            while (true) {
                if (!busy) {
                    nativeState = if (!RogPowerControls.nativeProfileAvailable) null else try {
                        RogPowerControls.nativeModeState()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    observedSaver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode
                }
                delay(5_000L)
            }
        }
    }
    fun openModes() {
        val opened = RogPowerControls.openNativeModes(context)
        result = if (opened) "Choose System modes in native ASUS settings" else "Open Settings → Battery → System modes manually"
    }
    val unified by BatterySaverRuntime.state.collectAsState()
    Text("Hail Battery Saver", style = MaterialTheme.typography.titleLarge)
    Text("${unified.apps.count { it.enabled }} managed apps · ${unified.apps.count { it.exemptUntil > 0 }} exemptions · ${unified.pending} saved system settings")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Global battery saving")
        Switch(checked = unified.global, enabled = !busy && BatterySaverRuntime.supported && RogPowerControls.available,
            onCheckedChange = { enabled -> task { BatterySaverRuntime.configure(context, global = enabled) } })
    }
    Text("Selected Home apps request system power saving while in the foreground. Android background restrictions remain per app.")
    Text("Display saving", style = MaterialTheme.typography.titleMedium)
    DisplaySaving.entries.forEach { profile ->
        FilterChip(selected = unified.display == profile, enabled = !busy && BatterySaverRuntime.supported,
            onClick = { task { BatterySaverRuntime.configure(context, display = profile) } },
            label = { Text(if (profile == DisplaySaving.EXTREME) "Extreme · lowest supported" else "Adaptive · up to 60 Hz") })
    }
    Text("Adaptive uses supported display modes. The panel and app rendering rates may differ.", style = MaterialTheme.typography.bodySmall)
    Text(unified.message, style = MaterialTheme.typography.bodySmall)
    OutlinedButton(enabled = !busy, onClick = { task {
        val report = AsusModeController.diagnosticReport(context)
        context.getSystemService(android.content.ClipboardManager::class.java)
            ?.setPrimaryClip(android.content.ClipData.newPlainText("Hail ASUS mode diagnostics", report))
        result = "ASUS automation diagnostics copied"
    } }) { Text("Copy ASUS automation diagnostics") }
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        OutlinedButton(onClick = {
            runCatching { context.startActivity(android.content.Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
        }) { Text("App battery notification settings") }
    }
    Text(if (nativeAutomatic) "Automatic ASUS selectors enabled on this firmware. Dynamic is the baseline; manual X Mode takes priority."
        else "Automatic ASUS selectors are disabled or unavailable on this firmware.")
    if (RogPowerControls.nativeProfileAvailable) {
        if (nativeAutomatic) {
            OutlinedButton(enabled = !busy, onClick = { task {
                try { result = UnifiedPowerEngine.disableNative(context) }
                finally {
                    nativeQualified = UnifiedPowerEngine.nativeQualified(context)
                    nativeAutomatic = UnifiedPowerEngine.nativeAutomatic(context)
                    BatterySaverRuntime.refresh()
                }
            } }) { Text("Disable automatic ASUS profile") }
        } else {
            OutlinedButton(enabled = !busy, onClick = { task {
                try { result = UnifiedPowerEngine.enableNative(context) }
                finally {
                    nativeAutomatic = UnifiedPowerEngine.nativeAutomatic(context)
                    BatterySaverRuntime.refresh()
                }
            } }) { Text("Enable automatic ASUS profile") }
        }
        if (AsusModeController.canRestorePrior(context)) {
            Text("A previous native test passed before an external baseline change failed. Select Dynamic in ASUS settings to restore that approval.")
            OutlinedButton(enabled = !busy, onClick = { task {
                try { result = UnifiedPowerEngine.restorePriorNative(context) }
                finally {
                    nativeQualified = UnifiedPowerEngine.nativeQualified(context)
                    nativeAutomatic = UnifiedPowerEngine.nativeAutomatic(context)
                    BatterySaverRuntime.refresh()
                }
            } }) { Text("Restore previous ASUS verification") }
        }
        Text(if (nativeQualified) "Native profile confirmed by you." else
            "Selector readback is available; physical power savings remain unverified.")
        OutlinedButton(enabled = !busy, onClick = { confirmQualification = true }) {
            Text("Test automatic ASUS Ultra Durable")
        }
    }
    if (confirmQualification) {
        AlertDialog(onDismissRequest = { confirmQualification = false },
            title = { Text("Test ASUS selector?") },
            text = { Text("Select Dynamic in ASUS settings first. Hail will request Ultra Durable using both selectors. Check Armoury Crate's native mode during the test, then return to Hail to confirm. Dynamic is restored on completion or timeout.") },
            confirmButton = { TextButton(onClick = {
                confirmQualification = false
                task {
                    try {
                        result = UnifiedPowerEngine.qualifyNative(context) {
                            val answer = CompletableDeferred<Boolean>()
                            nativeVerification = answer
                            try { answer.await() }
                            finally { nativeVerification = null }
                        }
                    }
                    catch (error: Exception) {
                        AsusModeTrace.record(context, "Qualification failed: ${error.message}")
                        throw error
                    } finally {
                        nativeQualified = UnifiedPowerEngine.nativeQualified(context)
                        nativeAutomatic = UnifiedPowerEngine.nativeAutomatic(context)
                        BatterySaverRuntime.refresh()
                    }
                }
            }) { Text("Run test") } },
            dismissButton = { TextButton(onClick = { confirmQualification = false }) { Text("Cancel") } })
    }
    nativeVerification?.let { answer ->
        AlertDialog(onDismissRequest = { answer.complete(false) },
            title = { Text("Verify Ultra Durable in ASUS") },
            text = {
                Column {
                    Text("Open ASUS system modes and check whether Ultra Durable is actually selected. Return here within 60 seconds.")
                    TextButton(onClick = { openModes() }) { Text("Open ASUS system modes") }
                }
            },
            confirmButton = { TextButton(onClick = { answer.complete(true) }) { Text("Ultra Durable is selected") } },
            dismissButton = { TextButton(onClick = { answer.complete(false) }) { Text("It did not switch") } })
    }
    HorizontalDivider()
    Text("Power & performance modes", style = MaterialTheme.typography.titleLarge)
    listOf(RogNativeMode.ULTRA_DURABLE, RogNativeMode.DYNAMIC, RogNativeMode.X_MODE).forEach { mode ->
        val active = nativeState?.mode == mode
        val description = when (mode) {
            RogNativeMode.ULTRA_DURABLE -> "Battery-focused ASUS profile"
            RogNativeMode.DYNAMIC -> "Balanced ASUS profile"
            RogNativeMode.X_MODE -> "Performance-focused ASUS profile"
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text(mode.label, color = if (active) RogRed else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium)
                Text(description, style = MaterialTheme.typography.bodySmall)
            }
            if (active) Text("ACTIVE", color = RogGreen, style = MaterialTheme.typography.labelSmall)
        }
    }
    Text("Current ASUS profile: ${nativeState?.mode?.label ?: "Unknown / unverified"}", style = MaterialTheme.typography.titleMedium)
    nativeState?.let { Text(it.evidence, style = MaterialTheme.typography.bodySmall) }
    if (RogPowerControls.nativeProfileAvailable && connection.ready) {
        OutlinedButton(enabled = !busy, onClick = { task { nativeState = RogPowerControls.nativeModeState() } }) {
            Text("Refresh native mode")
        }
        val mode = nativeState?.mode
        val turnOn = mode != RogNativeMode.X_MODE
        Button(enabled = !busy && nativeState?.tileConfigured == true &&
            nativeState?.chargingMode != null &&
            RogNativeModeProfile.mayToggle(mode, turnOn), onClick = { task {
                // Clear old observation before a potentially uncertain request.
                nativeState = null
                try { result = RogPowerControls.requestXMode(turnOn) }
                finally {
                    nativeState = try { RogPowerControls.nativeModeState() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
            } }) { Text(if (turnOn) "Request X Mode (experimental)" else "Turn X Mode off (experimental)") }
        Text("Uses the native ASUS tile once; verifies all three mode indicators. Turning off X Mode lets ASUS choose the restored profile. No automatic retries or direct settings writes.")
    }
    Button(onClick = { openModes() }) { Text("Open ASUS system modes (Dynamic / Ultra Durable / Advanced)") }
    var showReference by remember { mutableStateOf(false) }
    val reference = remember(context) {
        runCatching { context.assets.open("rog/ai2501-power-modes.txt").bufferedReader().use { it.readText() } }.getOrNull()
    }
    if (reference != null) {
        Text("AI2501 power-mode reference", style = MaterialTheme.typography.titleMedium)
        Text("Supplied capture for firmware 36.0810.1810.96. Reference only; current device settings may differ.",
            style = MaterialTheme.typography.bodySmall)
        Text("Dynamic: 9 · X Mode: 5 · Ultra Durable: 11", style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { showReference = !showReference }) {
            Text(if (showReference) "Hide reference log" else "Show reference log")
        }
        if (showReference) {
            Text(reference, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("ASUS power-mode reference", reference))
                result = "Reference log copied"
            }) { Text("Copy reference log") }
        }
    }
    Text("ASUS mode discovery", style = MaterialTheme.typography.titleMedium)
    Text("Select each mode in ASUS settings, return here, and capture it. No unknown OEM settings are written.")
    listOf("Dynamic", "X Mode", "Ultra Durable", "Advanced / other").forEach { mode ->
        OutlinedButton(enabled = !busy && RogPowerControls.available && connection.ready,
            onClick = { task {
                val snapshot = RogPowerControls.nativeModeSnapshot()
                val expected = RogNativeMode.entries.firstOrNull { it.label == mode }
                val observed = RogNativeModeProfile.decodeSnapshot(snapshot)
                if (RogPowerControls.nativeProfileAvailable && expected != null && expected != observed) {
                    result = "Capture rejected: expected $mode, observed ${observed?.label ?: "unknown or inconsistent"}. Select the native mode and retry."
                } else {
                    captured = captured + (mode to snapshot)
                    result = "$mode capture: ${snapshot.size} relevant settings"
                }
            } }) { Text(if (mode in captured) "Recapture $mode" else "Capture $mode") }
    }
    if (captured.size >= 2) {
        val keys = captured.values.flatMap { it.keys }.distinct().sorted().filter { key ->
            captured.values.mapNotNull { it[key] }.distinct().size > 1
        }
        Text("Differential OEM settings: ${keys.size}")
        keys.take(20).forEach { key ->
            Text("$key · " + captured.entries.joinToString { (label, values) -> "$label=${values[key] ?: "?"}" },
                style = MaterialTheme.typography.bodySmall)
        }
    }
    OutlinedButton(enabled = !busy && RogPowerControls.available && connection.ready,
        onClick = { task { tileEvidence = RogPowerControls.nativeTileEvidence() } }) { Text("Discover native power-mode Quick Settings tiles") }
    if (tileEvidence.isNotEmpty()) Text(tileEvidence, style = MaterialTheme.typography.bodySmall)
    if (captured.isNotEmpty() || tileEvidence.isNotEmpty()) {
        TextButton(onClick = {
            val report = "ASUS power modes · ${android.os.Build.FINGERPRINT}\n" +
                captured.entries.joinToString("\n") { (mode, values) ->
                    "$mode:\n" + values.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }
                } + "\nNative activity candidates: " + RogPowerControls.nativeModeScreens(context)
                    .joinToString { it.component.flattenToShortString() } + "\n" + tileEvidence
            context.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText("ASUS power modes", report))
            result = "Power mode discovery copied"
        }) { Text("Copy power-mode evidence") }
        TextButton(onClick = { captured = emptyMap(); tileEvidence = "" }) { Text("Clear captures") }
    }
    HorizontalDivider()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            Text("Android Battery Saver")
            Text(when (observedSaver) { true -> "On"; false -> "Off"; null -> "Unknown" },
                style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = observedSaver == true, enabled = !busy && observedSaver != null && RogPowerControls.available,
            onCheckedChange = { enabled -> task { result = RogPowerControls.setAndroidSaver(context, enabled) } })
    }
    Text("Android Battery Saver is separate from ASUS Ultra Durable. The OS may refuse changes while charging.")
    Text("Per-app battery controls: long-press an app on Home. A verified Android background restriction adds a battery badge at the lower-right of its icon. Native ASUS settings remain available separately.")
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (result.isNotEmpty()) Text(result)
    Spacer(Modifier.height(4.dp))
}


