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
internal fun RogPowerPanel(context: Context, powerSaver: Boolean?, owner: LifecycleOwner,
    onNativeModeChanged: (String?) -> Unit) {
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
    LaunchedEffect(nativeState) { onNativeModeChanged(nativeState?.mode?.label) }
    fun openModes() {
        val opened = RogPowerControls.openNativeModes(context)
        result = if (opened) "Choose System modes in native ASUS settings" else "Open Settings → Battery → System modes manually"
    }
    val unified by BatterySaverRuntime.state.collectAsState()
    var showDiagnostics by remember { mutableStateOf(false) }
    var showStatus by remember { mutableStateOf(false) }
    val selected = unified.apps.firstOrNull { it.enabled && it.pkg == unified.foreground }
    val warnings = unified.message.lineSequence().filter { line ->
        listOf("failed", "unavailable", "pending", "not confirmed", "requires", "could not", "paused", "disagree", "stopped",
            "another ASUS profile", "firmware changed")
            .any { line.contains(it, ignoreCase = true) }
    }.distinct().toList()
    RogConsoleCard {
        RogSectionTitle("POWER CONTROL", "Foreground policies and device state")
        Text("Hail Battery Saver", style = MaterialTheme.typography.headlineSmall)
        Text(when {
            selected != null && selected.exemptUntil > 0 -> "Paused for this app"
            unified.global -> "Global policy enabled"
            unified.followingAndroid && unified.powerRequested -> "Following Android Battery Saver"
            selected != null -> "Managed app in foreground"
            unified.apps.none { it.enabled } -> "No apps marked"
            else -> "Waiting for a marked app"
        }, color = RogCyan, style = MaterialTheme.typography.titleMedium)
        Text("${unified.apps.count { it.enabled }} managed apps · ${unified.pending} saved settings",
            style = MaterialTheme.typography.bodySmall)
        Text(if (selected != null) "Foreground policy · ${selected.pkg}"
            else "Selected apps request Android Battery Saver, the lowest configured display rate and Ultra Durable.",
            style = MaterialTheme.typography.bodySmall)
        unified.lastAppResult?.let {
            Text("Last marked app · $it", style = MaterialTheme.typography.bodyMedium)
        }
        if (unified.backgroundPending > 0) {
            Text("Background restrictions pending for ${unified.backgroundPending} apps. Foreground saving is independent.",
                color = RogAmber, style = MaterialTheme.typography.bodySmall)
        }
        Text("When the app leaves the foreground, Hail restores settings it changed. Manual X Mode takes priority.",
            style = MaterialTheme.typography.bodySmall)
        if (!RogPowerControls.available) {
            Text("Connect Shizuku to apply or restore power settings.", color = RogAmber,
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = !busy, onClick = { task {
                val granted = ShizukuConnection.requestPermission()
                BatterySaverRuntime.refresh()
                result = if (granted) "Shizuku connected. Checking saved policies."
                    else "Start Shizuku and grant Hail access to apply power settings."
            } }) { Text("Connect Shizuku") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Global battery saving", style = MaterialTheme.typography.titleMedium)
                Text("Apply beyond selected apps", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = unified.global, enabled = !busy && BatterySaverRuntime.supported && (unified.global || RogPowerControls.available),
                onCheckedChange = { enabled -> task { BatterySaverRuntime.configure(context, global = enabled) } })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Follow Android Battery Saver", style = MaterialTheme.typography.titleMedium)
                Text("Request Ultra Durable while Android saving is on", style = MaterialTheme.typography.bodySmall)
                if (unified.followAndroid && !unified.observerRequested) Text(
                    "Hail stays active in the background only while an app is marked or global saving is on.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = unified.followAndroid, enabled = !busy && BatterySaverRuntime.supported,
                onCheckedChange = { enabled -> task { BatterySaverRuntime.configure(context, followAndroid = enabled) } })
        }
        if (unified.followAndroid || unified.observerRequested) BackgroundAccessHint(context)
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Android Battery Saver", style = MaterialTheme.typography.titleMedium)
                Text(when (observedSaver) { true -> "Device reports on"; false -> "Device reports off"; null -> "State unknown" },
                    style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = observedSaver == true, enabled = !busy && observedSaver != null && RogPowerControls.available,
                onCheckedChange = { enabled -> task { result = RogPowerControls.setAndroidSaver(context, enabled) } })
        }
        Text(when {
            unified.ultraConfirmed -> "Ultra Durable selectors confirmed"
            !RogPowerControls.available -> "Waiting for Shizuku"
            !RogPowerControls.nativeProfileAvailable -> "Automatic Ultra Durable unavailable on this firmware"
            !nativeAutomatic -> "Automatic ASUS mode is off"
            nativeState?.mode == RogNativeMode.X_MODE -> "X Mode takes priority"
            unified.powerRequested -> "Ultra Durable unconfirmed · see policy status"
            else -> "Ready for a marked app"
        }, color = when {
            unified.ultraConfirmed -> RogGreen
            !nativeAutomatic || unified.powerRequested -> RogAmber
            else -> RogCyan
        },
            style = MaterialTheme.typography.bodySmall)
        if (warnings.isNotEmpty()) {
            HorizontalDivider()
            Text("Power policy needs attention", color = RogAmber, style = MaterialTheme.typography.titleSmall)
            Text(warnings.first(), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { showStatus = true }) { Text("Show status details below") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (result.isNotEmpty()) {
            Text(result, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { result = "" }) { Text("Dismiss message") }
        }
    }
    RogConsoleCard {
        RogSectionTitle("DISPLAY", "Requested refresh rate while saving")
        DisplaySaving.entries.forEach { profile ->
            FilterChip(selected = unified.display == profile, enabled = !busy && BatterySaverRuntime.supported,
                onClick = { task { BatterySaverRuntime.configure(context, display = profile) } },
                label = { Text(if (profile == DisplaySaving.EXTREME) "Lowest supported" else "Adaptive · up to 60 Hz") })
        }
        Text("The display mode and app frame rate may differ.", style = MaterialTheme.typography.bodySmall)
    }
    RogConsoleCard {
        RogSectionTitle("ASUS SYSTEM MODE", "Dynamic baseline · manual X Mode takes priority")
        Text(nativeState?.mode?.label ?: "Profile unavailable", style = MaterialTheme.typography.titleLarge,
            color = if (nativeState?.mode != null) RogGreen else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (nativeAutomatic) "Automatic Ultra Durable requests enabled"
            else "Automatic ASUS requests disabled or unavailable", style = MaterialTheme.typography.bodySmall)
        if (!com.aistra.hail.charging.AsusGlobalModeProfile.supports(android.os.Build.FINGERPRINT)) {
            Text("This firmware is outside the experimental ASUS profile. Native mode changes remain manual. If Ultra Durable is still selected after a system update, choose Dynamic in ASUS settings.",
                color = RogAmber, style = MaterialTheme.typography.bodySmall)
        }
        if (RogPowerControls.nativeProfileAvailable) {
            OutlinedButton(enabled = !busy, onClick = { task {
                try { result = if (nativeAutomatic) UnifiedPowerEngine.disableNative(context)
                    else UnifiedPowerEngine.enableNative(context) }
                finally {
                    nativeAutomatic = UnifiedPowerEngine.nativeAutomatic(context)
                    nativeQualified = UnifiedPowerEngine.nativeQualified(context)
                    BatterySaverRuntime.refresh()
                }
            } }) { Text(if (nativeAutomatic) "Disable automatic ASUS mode" else "Enable automatic ASUS mode") }
        }
        Button(onClick = { openModes() }) { Text("Open ASUS system modes") }
        if (RogPowerControls.nativeProfileAvailable && connection.ready) {
            val mode = nativeState?.mode
            val turnOn = mode != RogNativeMode.X_MODE
            OutlinedButton(enabled = !busy && nativeState?.tileConfigured == true &&
                nativeState?.chargingMode != null && RogNativeModeProfile.mayToggle(mode, turnOn),
                onClick = { task {
                    nativeState = null
                    try { result = RogPowerControls.requestXMode(turnOn) }
                    finally {
                        nativeState = try { RogPowerControls.nativeModeState() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                } }) { Text(if (turnOn) "Request X Mode (experimental)" else "Turn off X Mode (experimental)") }
        }
    }
    RogConsoleCard {
        RogSectionTitle("STATUS", "Observed state and recovery")
        TextButton(onClick = { showStatus = !showStatus }) {
            Text(if (showStatus) "Hide policy status" else "Show policy status")
        }
        if (showStatus) {
            Text(unified.message.ifBlank { "No status details available" }, style = MaterialTheme.typography.bodySmall)
            nativeState?.let { Text(it.evidence, style = MaterialTheme.typography.bodySmall) }
        }
    }
    RogConsoleCard {
        RogSectionTitle("ADVANCED", "Diagnostics and native profile testing")
        TextButton(onClick = { showDiagnostics = !showDiagnostics }) {
            Text(if (showDiagnostics) "Hide diagnostics" else "Show diagnostics")
        }
        if (showDiagnostics) {
            OutlinedButton(enabled = !busy, onClick = { task {
                val report = AsusModeController.diagnosticReport(context)
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Hail ASUS mode diagnostics", report))
                result = "ASUS automation diagnostics copied"
            } }) { Text("Copy ASUS diagnostics") }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
                }) { Text("Notification settings") }
            }
            if (RogPowerControls.nativeProfileAvailable) {
                if (AsusModeController.canRestorePrior(context)) {
                    Text("Select Dynamic in ASUS settings before restoring the previous verification.")
                    OutlinedButton(enabled = !busy, onClick = { task {
                        try { result = UnifiedPowerEngine.restorePriorNative(context) }
                        finally {
                            nativeQualified = UnifiedPowerEngine.nativeQualified(context)
                            nativeAutomatic = UnifiedPowerEngine.nativeAutomatic(context)
                            BatterySaverRuntime.refresh()
                        }
                    } }) { Text("Restore previous verification") }
                }
                Text(if (nativeQualified) "Native profile confirmed by you." else
                    "Physical power savings remain unverified.")
                OutlinedButton(enabled = !busy, onClick = { confirmQualification = true }) {
                    Text("Test Ultra Durable")
                }
            }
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
    if (showDiagnostics) RogConsoleCard {
        RogSectionTitle("DEVICE EVIDENCE", "Read-only captures and reference data")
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
    }
    Spacer(Modifier.height(4.dp))
}
