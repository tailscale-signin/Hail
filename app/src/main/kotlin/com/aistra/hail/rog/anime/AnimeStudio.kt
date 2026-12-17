package com.aistra.hail.rog.anime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.aistra.hail.rog.RogDevice
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun AnimeStudio(context: Context, owner: LifecycleOwner) {
    if (!RogDevice.isAsus) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    Text("AniMe Vision Studio", style = MaterialTheme.typography.titleLarge)
    Text("Rear-display animation creator and Shizuku hardware discovery. No direct hardware driver has been qualified.")
    OutlinedButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Collapse AniMe Vision Studio" else "Open AniMe Vision Studio")
    }
    if (!expanded) return
    AnimeStudioControls(context, owner)
}

@Composable
private fun AnimeStudioControls(context: Context, owner: LifecycleOwner) {
    var effectName by rememberSaveable { mutableStateOf(AnimeEffect.REACTOR.name) }
    var fps by rememberSaveable { mutableIntStateOf(25) }
    var cycles by rememberSaveable { mutableIntStateOf(1) }
    var brightness by rememberSaveable { mutableIntStateOf(80) }
    var preview by rememberSaveable { mutableStateOf(true) }
    var adaptive by rememberSaveable { mutableStateOf(true) }
    var frame by remember { mutableStateOf(ByteArray(AnimeRenderer.COLS * AnimeRenderer.ROWS)) }
    var previewStatus by remember { mutableStateOf("") }
    var pendingConfig by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val config = AnimeConfig(AnimeEffect.entries.firstOrNull { it.name == effectName } ?: AnimeEffect.REACTOR, fps, cycles, brightness)
    val app = context.applicationContext
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/gif")) { uri ->
        val requested = pendingConfig?.let(AnimeConfig::parse)
        pendingConfig = null
        if (uri != null && requested != null && !busy) {
            busy = true
            message = "Generating GIF…"
            scope.launch {
                try {
                    val bytes = withContext(Dispatchers.Default) {
                        val job = currentCoroutineContext()
                        AnimeGif.encode(requested, checkActive = { job.ensureActive() })
                    }
                    withContext(Dispatchers.IO) {
                        requireNotNull(app.contentResolver.openOutputStream(uri, "w")) { "Cannot open selected document" }.use { it.write(bytes) }
                    }
                    message = "Saved ${bytes.size / 1024} KiB GIF. Import it through the native AniMe Vision editor."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    message = "Export failed: ${error.message ?: "document unavailable"}. The chosen document may be incomplete."
                } finally {
                    busy = false
                }
            }
        } else if (uri != null) {
            message = "Export request was interrupted. Please export again."
        } else {
            message = "Export cancelled"
        }
    }
    LaunchedEffect(owner, config, preview, adaptive, busy) {
        frame = AnimeRenderer.frame(config, 0)
        if (!preview || busy) {
            previewStatus = if (busy) "Paused during export" else "Preview paused"
            return@LaunchedEffect
        }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val power = app.getSystemService(PowerManager::class.java)
            val start = SystemClock.elapsedRealtime()
            try {
                while (true) {
                    val thermal = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus else null
                    val severe = thermal != null && thermal >= PowerManager.THERMAL_STATUS_SEVERE
                    val moderate = thermal != null && thermal >= PowerManager.THERMAL_STATUS_MODERATE
                    val cap = when {
                        severe -> 0
                        adaptive && (moderate || power?.isPowerSaveMode == true) -> minOf(config.fps, 10)
                        else -> config.fps
                    }
                    previewStatus = when {
                        severe -> "Paused for thermal protection"
                        cap < config.fps -> "Preview throttled for power/thermal state"
                        else -> "Preview target: $cap FPS (not measured hardware FPS)"
                    }
                    if (cap == 0) { delay(1000); continue }
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val index = ((elapsed % 2000L) * config.fps / 1000).toInt()
                    frame = withContext(Dispatchers.Default) { AnimeRenderer.frame(config, index) }
                    val interval = 1000L / cap
                    delay(interval - ((SystemClock.elapsedRealtime() - start) % interval))
                }
            } finally {
                previewStatus = "Preview stopped"
            }
        }
    }
    Text("Logical LED preview — not the physical ASUS pixel map")
    Canvas(Modifier.fillMaxWidth().aspectRatio(266f / 247f)) {
        drawRect(Color(0xFF090909))
        val dx = size.width / AnimeRenderer.COLS
        val dy = size.height / AnimeRenderer.ROWS
        val radius = minOf(dx, dy) * .31f
        for (y in 0 until AnimeRenderer.ROWS) for (x in 0 until AnimeRenderer.COLS) {
            val v = frame[y * AnimeRenderer.COLS + x].toInt() / 15f
            val light = .06f + .94f * v
            drawCircle(Color(light, light, light), radius, Offset((x + .5f) * dx, (y + .5f) * dy))
        }
    }
    Text(previewStatus, style = MaterialTheme.typography.bodySmall)
    Text("Effect: ${config.effect.label}", style = MaterialTheme.typography.titleMedium)
    AnimeEffect.entries.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { effect ->
                FilterChip(selected = config.effect == effect, onClick = { effectName = effect.name },
                    label = { Text(effect.label) }, modifier = Modifier.weight(1f), enabled = !busy)
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    Text("GIF frame rate: $fps FPS · ${config.frames} frames · 2-second loop")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        AnimeConfig.FPS.forEach { rate ->
            FilterChip(selected = fps == rate, onClick = { fps = rate }, label = { Text("$rate") }, enabled = !busy)
        }
    }
    Text("Speed: $cycles×")
    Slider(value = cycles.toFloat(), onValueChange = { cycles = it.roundToInt().coerceIn(1, 4) },
        valueRange = 1f..4f, steps = 2, enabled = !busy)
    Text("Artwork brightness: $brightness%")
    Slider(value = brightness.toFloat(), onValueChange = { brightness = it.roundToInt().coerceIn(10, 100) },
        valueRange = 10f..100f, enabled = !busy)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Animate preview", Modifier.weight(1f))
        Switch(checked = preview, onCheckedChange = { preview = it })
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Adaptive preview frame rate", Modifier.weight(1f))
        Switch(checked = adaptive, onCheckedChange = { adaptive = it })
    }
    Text("Thermal pause is always enabled. GIF FPS and artwork brightness do not set physical LED timing or brightness.")
    Button(enabled = !busy && pendingConfig == null, onClick = {
        pendingConfig = config.serialize()
        try {
            export.launch("anime-${config.effect.name.lowercase()}-${config.fps}fps.gif")
        } catch (_: Exception) {
            pendingConfig = null
            message = "No document picker available"
        }
    }) { Text("Export looping GIF (266 × 247)") }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message.isNotBlank()) Text(message)
    OutlinedButton(onClick = {
        val intent = listOf("com.asus.gamecenter", "com.asus.armourycrate").firstNotNullOfOrNull {
            runCatching { context.packageManager.getLaunchIntentForPackage(it) }.getOrNull()
        }
        message = if (intent != null && runCatching { context.startActivity(intent) }.isSuccess)
            "Open AniMe Vision and import your saved GIF."
        else "Open Armoury Crate manually, then AniMe Vision and import your saved GIF."
    }) { Text("Open native ASUS editor") }
    HorizontalDivider()
    AnimeDiscoveryControls(context)
}

@Composable
private fun AnimeDiscoveryControls(context: Context) {
    val connection by ShizukuConnection.state.collectAsState()
    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var report by remember { mutableStateOf<AnimeHardwareDiscovery.Report?>(null) }
    var details by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(connection.ready, connection.uid, connection.generation) {
        report = null
    }
    Text("AniMe Vision Hardware Engine", style = MaterialTheme.typography.titleLarge)
    Text("Driver state: Unqualified · direct LED rendering disabled", color = MaterialTheme.colorScheme.error)
    Text("Shizuku: ${connection.status.name} · UID ${connection.uid ?: "unknown"}")
    Text("Discovery only enumerates candidate ASUS services, vendor HALs, LED nodes and packages. It does not invoke undocumented transactions or write hardware.")
    if (!connection.ready) {
        OutlinedButton(enabled = connection.status == ShizukuConnection.Status.PERMISSION_REQUIRED && !scanning,
            onClick = { scope.launch { status = if (ShizukuConnection.requestPermission()) "Authorized" else "Authorization unavailable" } }) {
            Text("Authorize Shizuku")
        }
    }
    Button(enabled = connection.ready && !scanning, onClick = {
        scanning = true
        report = null
        status = "Starting hardware scan"
        scope.launch {
            try {
                report = AnimeHardwareDiscovery.scan { done, total -> status = "Inspected $done / $total interfaces" }
                status = "Scan complete — candidates only, no hardware driver established"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = error.message ?: "Discovery unavailable"
            } finally {
                scanning = false
            }
        }
    }) { Text("Scan rear-display hardware") }
    if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status.isNotBlank()) Text(status)
    val result = report
    if (result != null) {
        result.sections.forEach { section ->
            Text("${section.name}: ${section.outcome} · ${section.candidates.size}")
            if (details) section.candidates.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        TextButton(onClick = { details = !details }) { Text(if (details) "Hide candidate names" else "Show candidate names") }
        OutlinedButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                ClipData.newPlainText("AniMe Vision discovery", result.text()))
            status = "Local report copied — review before sharing"
        }) { Text("Copy hardware discovery report") }
    }
    Text("Native ASUS playback remains untouched. Persistent privileged rendering requires a verified model-specific driver and restoration protocol.")
}
