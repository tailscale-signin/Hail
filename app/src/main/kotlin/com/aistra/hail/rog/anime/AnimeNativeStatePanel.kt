package com.aistra.hail.rog.anime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AnimeNativeStatePanel(context: Context, enabled: Boolean) {
    val connection by ShizukuConnection.state.collectAsState()
    var captures by remember { mutableStateOf(emptyList<AnimeNativeState.Capture>()) }
    var running by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(connection.ready, connection.uid, connection.generation) {
        captures = emptyList()
    }
    val changes = if (captures.size == 3) AnimeNativeState.compare(captures[0], captures[1], captures[2]) else emptyList()
    Text("Native AniMe Vision state comparison", style = MaterialTheme.typography.titleMedium)
    Text("Capture with the native rear display off, manually enable one AniMe Vision effect, capture again, then restore the original setting and capture once more. Only numeric rear-display-related settings are retained. Correlation is not hardware qualification.")
    val labels = listOf("Capture original state", "Capture native change", "Capture restored state")
    Button(enabled = enabled && connection.ready && !running && captures.size < 3, onClick = {
        if (running) return@Button
        running = true
        scope.launch {
            try {
                val next = AnimeNativeState.capture()
                if (captures.firstOrNull()?.identity?.let { it != next.identity } == true ||
                    AnimeHardwareDiscovery.currentIdentity() != next.identity) {
                    captures = emptyList(); message = "Connection changed; restart comparison"
                } else {
                    captures = captures + next
                    message = "Captured ${captures.size}/3 · ${next.values.size} numeric candidates"
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { message = error.message ?: "Capture unavailable" }
            finally { running = false }
        }
    }) { Text(labels.getOrElse(captures.size) { "Comparison complete" }) }
    TextButton(enabled = !running, onClick = { captures = emptyList(); message = "Comparison reset" }) { Text("Reset comparison") }
    if (message.isNotBlank()) Text(message)
    if (captures.size == 3) {
        Text(if (changes.isEmpty()) "No matching numeric state transition observed. Other vendor interfaces may still exist."
            else "${changes.size} correlated candidates — no write access established")
        changes.forEach { Text("${it.key}: ${it.original} → ${it.changed} → ${it.original}") }
    }
    OutlinedButton(enabled = !running && captures.isNotEmpty(), onClick = {
        val report = buildString {
            appendLine("Hail AniMe Vision native state comparison (read-only)")
            captures.forEachIndexed { index, capture ->
                appendLine("Capture ${index + 1} · ${capture.identity.firmware} · UID ${capture.identity.uid}")
                capture.values.forEach { (key, value) -> appendLine("$key=$value") }
            }
            changes.forEach { appendLine("Candidate ${it.key}: ${it.original} -> ${it.changed} -> ${it.original}") }
        }
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("AniMe Vision state comparison", report))
            message = "Local comparison copied; review before sharing"
        }
    }) { Text("Copy native state comparison") }
}
