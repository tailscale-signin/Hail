package com.aistra.hail.rog

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RogDiscoveryPanel(context: Context) {
    if (!RogDevice.isAsus) return
    val connection by ShizukuConnection.state.collectAsState()
    var captures by remember { mutableStateOf(emptyList<RogDiscovery.Snapshot>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(connection.generation, connection.uid, connection.ready) {
        captures = emptyList()
    }
    val stages = listOf("Capture original settings", "Capture after native change", "Capture after restoring original")
    val latest = captures.lastOrNull()
    val matches = if (captures.size == 3) RogDiscovery.transitions(captures[0], captures[1], captures[2]) else emptyList()
    Text("Hardware interface discovery", style = MaterialTheme.typography.titleLarge)
    Text("Read-only. Change one ASUS setting manually, capture it, then restore it manually and capture again. Disable competing automation first. A matching change is a candidate, not permission or proof of hardware control.")
    Text("Shizuku: ${connection.status.name}")
    Button(enabled = connection.ready && !busy && captures.size < 3, onClick = {
        if (busy) return@Button
        busy = true
        scope.launch {
            try {
                val snapshot = RogDiscovery.capture()
                if (captures.firstOrNull()?.identity?.let { it != snapshot.identity } == true) {
                    captures = emptyList()
                    message = "Connection changed. Restart capture."
                } else {
                    captures = captures + snapshot
                    message = "Captured ${captures.size} of 3"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message = error.message ?: "Capture unavailable"
            } finally { busy = false }
        }
    }) { Text(stages.getOrElse(captures.size) { "Capture complete" }) }
    OutlinedButton(enabled = !busy, onClick = { captures = emptyList(); message = "Ready for original capture" }) { Text("Reset discovery") }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message.isNotBlank()) Text(message)
    latest?.values?.forEach { (key, value) -> Text("$key: $value", style = MaterialTheme.typography.bodySmall) }
    if (captures.size == 3) {
        Text(if (matches.isEmpty()) "No stable matching transition among allowlisted controls."
            else "Correlated candidates: ${matches.size}", style = MaterialTheme.typography.titleMedium)
        matches.forEach { Text("${it.key}: ${it.normal} → ${it.changed} → ${it.normal}") }
    }
    OutlinedButton(enabled = !busy && captures.isNotEmpty(), onClick = {
        val report = buildString {
            appendLine("Hail ASUS read-only discovery")
            appendLine("Correlations only; no writes or qualification grants")
            captures.forEachIndexed { i, capture ->
                appendLine("Capture ${i + 1}")
                appendLine("Firmware: ${capture.identity.fingerprint}")
                appendLine("Backend UID: ${capture.identity.uid}")
                capture.values.forEach { (key, value) -> appendLine("$key=$value") }
            }
            matches.forEach { appendLine("Candidate ${it.key}: ${it.normal} -> ${it.changed} -> ${it.normal}") }
        }
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("ASUS hardware discovery", report))
            message = "Local report copied; review before sharing"
        }
    }) { Text("Copy discovery report") }
}
