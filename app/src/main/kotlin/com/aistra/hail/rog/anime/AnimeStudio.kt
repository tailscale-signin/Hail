package com.aistra.hail.rog.anime

import com.aistra.hail.ui.HailSlider
import com.aistra.hail.ui.motionEnabled
import com.aistra.hail.rog.copyEvidence
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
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
    var duration by rememberSaveable { mutableIntStateOf(2) }
    var artwork by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(ArtworkMode.PROCEDURAL.name) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var brush by rememberSaveable { mutableIntStateOf(15) }
    var mirror by rememberSaveable { mutableStateOf(false) }
    var undo by remember { mutableStateOf(emptyList<String>()) }
    var preview by rememberSaveable { mutableStateOf(true) }
    var adaptive by rememberSaveable { mutableStateOf(true) }
    var frame by remember { mutableStateOf(ByteArray(AnimeRenderer.COLS * AnimeRenderer.ROWS)) }
    var previewStatus by remember { mutableStateOf("") }
    var pendingConfig by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var benchmark by remember { mutableStateOf<AnimeRenderBenchmark.Result?>(null) }
    var playback by remember { mutableStateOf<AnimePlayback.Report?>(null) }
    var playbackJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val scope = rememberCoroutineScope()
    val config = AnimeConfig(AnimeEffect.entries.firstOrNull { it.name == effectName } ?: AnimeEffect.REACTOR,
        fps, cycles, brightness, duration, ArtworkMode.entries.firstOrNull { it.name == mode } ?: ArtworkMode.PROCEDURAL, artwork)
    val app = context.applicationContext
    val projects = remember(app) { app.getSharedPreferences("hail_anime_studio", Context.MODE_PRIVATE) }
    fun updateArt(next: String) {
        if (next != artwork) { undo = (undo + artwork).takeLast(32); artwork = next }
    }
    fun load(config: AnimeConfig) {
        effectName = config.effect.name; fps = config.fps; cycles = config.cycles; brightness = config.brightness
        duration = config.duration; mode = config.artworkMode.name; artwork = config.pixels; undo = emptyList()
    }
    val importImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            busy = true; message = "Importing static artwork…"
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        AnimeArtworkImport.read(app.contentResolver, uri) { job.ensureActive() }
                    }
                    updateArt(imported); mode = ArtworkMode.PULSE.name; editing = true
                    message = "Artwork imported. Animated files use only the first decoded frame."
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { message = "Import failed: ${error.message ?: "unavailable"}" }
                finally { busy = false }
            }
        }
    }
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
    LaunchedEffect(owner, config, preview, adaptive, busy, editing) {
        frame = withContext(Dispatchers.Default) { AnimeRenderer.frame(config, 0) }
        if (!preview || busy || editing) {
            previewStatus = if (busy) "Paused during file operation" else if (editing) "Editing logical artwork" else "Preview paused"
            return@LaunchedEffect
        }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val power = app.getSystemService(PowerManager::class.java)
            val start = SystemClock.elapsedRealtime()
            try {
                while (true) {
                    if (!app.motionEnabled()) {
                        previewStatus = "Preview paused by system animation settings"
                        delay(1000)
                        continue
                    }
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
                    val index = ((elapsed % (config.duration * 1000L)) * config.fps / 1000).toInt()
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
    val currentPaint by rememberUpdatedState<(Int, Int) -> Unit>({ x, y ->
        if (!busy) updateArt(AnimeArtwork.paint(artwork, x, y, brush, mirror))
    })
    val editorModifier = if (editing && !busy) Modifier.pointerInput(Unit) {
        detectTapGestures { point ->
            if (size.width > 0 && size.height > 0) currentPaint(
                (point.x * AnimeRenderer.COLS / size.width).toInt(),
                (point.y * AnimeRenderer.ROWS / size.height).toInt())
        }
    } else Modifier
    Canvas(Modifier.fillMaxWidth().aspectRatio(266f / 247f).then(editorModifier)) {
        drawRect(Color(0xFF090909))
        val dx = size.width / AnimeRenderer.COLS
        val dy = size.height / AnimeRenderer.ROWS
        val radius = minOf(dx, dy) * .31f
        for (y in 0 until AnimeRenderer.ROWS) for (x in 0 until AnimeRenderer.COLS) {
            val i = y * AnimeRenderer.COLS + x
            val v = (if (editing) AnimeArtwork.level(artwork, i) else frame[i].toInt()) / 15f
            val light = .06f + .94f * v
            drawCircle(Color(light, light, light), radius, Offset((x + .5f) * dx, (y + .5f) * dy))
        }
    }
    Text(previewStatus, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Pixel editor (tap to paint)", Modifier.weight(1f))
        Switch(checked = editing, enabled = !busy, onCheckedChange = { editing = it })
    }
    Text("Artwork mode")
    ArtworkMode.entries.forEach { option ->
        FilterChip(selected = config.artworkMode == option, onClick = { mode = option.name }, enabled = !busy,
            label = { Text(when (option) {
                ArtworkMode.PROCEDURAL -> "Procedural animation only"
                ArtworkMode.OVERLAY -> "Overlay custom pixels"
                ArtworkMode.PULSE -> "Pulse custom artwork"
            }) })
    }
    if (editing) {
        Text("Brush brightness: $brush / 15 (0 = erase)")
        HailSlider(label = "Brush brightness", value = brush.toFloat(), onValueChange = { brush = it.roundToInt().coerceIn(0, 15) },
            valueRange = 0f..15f, steps = 14, enabled = !busy)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Mirror horizontally", Modifier.weight(1f))
            Switch(checked = mirror, enabled = !busy, onCheckedChange = { mirror = it })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = !busy && undo.isNotEmpty(), onClick = { artwork = undo.last(); undo = undo.dropLast(1) }) { Text("Undo") }
            TextButton(enabled = !busy, onClick = { updateArt(AnimeArtwork.invert(artwork)) }) { Text("Invert") }
            TextButton(enabled = !busy, onClick = { updateArt("") }) { Text("Clear") }
        }
    }
    OutlinedButton(enabled = !busy, onClick = {
        try { importImage.launch(arrayOf("image/*")) } catch (_: Exception) { message = "No image picker available" }
    }) { Text("Import static image") }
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
    Text("GIF frame rate: $fps FPS · ${config.frames} frames · $duration-second loop")
    Text("Loop duration: $duration seconds")
    HailSlider(label = "Loop duration in seconds", value = duration.toFloat(), onValueChange = { duration = it.roundToInt().coerceIn(1, 4) },
        valueRange = 1f..4f, steps = 2, enabled = !busy)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        AnimeConfig.FPS.forEach { rate ->
            FilterChip(selected = fps == rate, onClick = { fps = rate }, label = { Text("$rate") }, enabled = !busy)
        }
    }
    Text("Animation cycles per loop: $cycles")
    HailSlider(label = "Animation cycles per loop", value = cycles.toFloat(), onValueChange = { cycles = it.roundToInt().coerceIn(1, 4) },
        valueRange = 1f..4f, steps = 2, enabled = !busy)
    Text("Artwork brightness: $brightness%")
    HailSlider(label = "Artwork brightness in percent", value = brightness.toFloat(), onValueChange = { brightness = it.roundToInt().coerceIn(10, 100) },
        valueRange = 10f..100f, enabled = !busy)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Animate preview", Modifier.weight(1f))
        Switch(checked = preview, enabled = !busy && !editing, onCheckedChange = { preview = it })
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Adaptive preview frame rate", Modifier.weight(1f))
        Switch(checked = adaptive, enabled = preview && !busy && !editing, onCheckedChange = { adaptive = it })
    }
    Text("Thermal pause is always enabled. GIF FPS and artwork brightness do not set physical LED timing or brightness.")
    OutlinedButton(enabled = !busy, onClick = {
        busy = true; benchmark = null; message = "Measuring local renderer…"
        scope.launch {
            try {
                benchmark = withContext(Dispatchers.Default) {
                    val job = currentCoroutineContext()
                    val power = app.getSystemService(PowerManager::class.java)
                    AnimeRenderBenchmark.run(config, checkActive = {
                        job.ensureActive()
                        check(Build.VERSION.SDK_INT < 29 ||
                            (power?.currentThermalStatus ?: 0) < PowerManager.THERMAL_STATUS_SEVERE) {
                            "Benchmark paused by thermal protection"
                        }
                    })
                }
                message = "Local benchmark complete — hardware not tested"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { message = error.message ?: "Benchmark unavailable" }
            finally { busy = false }
        }
    }) { Text("Benchmark animation renderer") }
    benchmark?.let { result ->
        Text("Local rendering: " + String.format(java.util.Locale.US, "%.0f frames/s · p95 %.2f ms", result.fps, result.p95Millis))
        Text("Consecutive duplicate frames: " + String.format(java.util.Locale.US, "%.1f%%", result.duplicatePercent))
        Text("Measures CPU artwork generation, not display or Shizuku transmission speed.")
    }
    OutlinedButton(enabled = !busy, onClick = {
        busy = true; playback = null; message = "Testing local playback transport…"
        playbackJob = scope.launch {
            try {
                val power = app.getSystemService(PowerManager::class.java)
                playback = withContext(Dispatchers.Default) {
                    AnimePlayback.run(config, AnimePlayback.Loopback(), 5_000,
                        now = SystemClock::elapsedRealtime, sleep = { delay(it) },
                        allowed = { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
                        thermalSafe = { Build.VERSION.SDK_INT < 29 ||
                            (power?.currentThermalStatus ?: 0) < PowerManager.THERMAL_STATUS_SEVERE })
                }
                message = "Local playback test finished — no LED or Shizuku transmission"
            } catch (cancelled: CancellationException) {
                message = "Local playback cancelled"
                throw cancelled
            } catch (error: Exception) {
                message = error.message ?: "Local playback unavailable"
            } finally { busy = false; playbackJob = null }
        }
    }) { Text("Run 5-second playback simulation") }
    if (playbackJob != null) TextButton(onClick = { playbackJob?.cancel() }) { Text("Stop playback test") }
    playback?.let { result ->
        Text("Local transport: ${result.stop.name} · ${result.elapsedMs} ms")
        Text("Acknowledged: ${result.sent} · duplicates omitted: ${result.duplicates} · missed slots: ${result.skipped}")
        Text(if (result.restorationConfirmed) "Local buffer cleared" else "Local cleanup not confirmed")
        Text("Simulation only. No physical driver or privileged transport is active.")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(enabled = !busy, onClick = {
            projects.edit().putString("saved_project", config.serialize()).apply(); message = "Project saved locally"
        }) { Text("Save project") }
        OutlinedButton(enabled = !busy, onClick = {
            val saved = projects.getString("saved_project", null)?.let(AnimeConfig::parse)
            if (saved != null) { load(saved); message = "Saved project loaded" } else message = "No valid saved project"
        }) { Text("Load project") }
    }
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
    Text("Discovery only reads candidate ASUS services, vendor HALs, LED node names, permission metadata, SELinux mode and packages. It does not invoke undocumented transactions or write hardware.")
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
            status = context.copyEvidence("AniMe Vision discovery", result.text(), "Local report copied. Review before sharing.")
        }) { Text("Copy hardware discovery report") }
    }
    HorizontalDivider()
    AnimeNativeStatePanel(context, enabled = !scanning)
    Text("Native ASUS playback remains untouched. The local transport simulator tests scheduling and acknowledgement only; privileged playback requires a verified model-specific driver and restoration protocol.")
}
