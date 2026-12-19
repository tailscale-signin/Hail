package com.aistra.hail.rog

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val RogRed = Color(0xFFFF4655)
internal val RogCyan = Color(0xFF56D9FF)
internal val RogGreen = Color(0xFF78E7AE)
internal val RogAmber = Color(0xFFFFBD69)
private val graphite = Color(0xFF141820)
private val edge = Color(0xFF343E4B)
private val muted = Color(0xFFB1BBCB)

@Composable
internal fun RogConsoleTheme(content: @Composable () -> Unit) {
    val typography = MaterialTheme.typography
    MaterialTheme(colorScheme = darkColorScheme(
        primary = RogRed, onPrimary = Color(0xFF170508),
        secondary = RogCyan, onSecondary = Color(0xFF001D25),
        tertiary = RogGreen, background = Color(0xFF090C12), onBackground = Color(0xFFF2F5FA),
        surface = Color(0xFF10141B), onSurface = Color(0xFFF2F5FA),
        surfaceVariant = graphite, onSurfaceVariant = muted, outline = edge,
        outlineVariant = edge, error = RogRed, surfaceTint = Color.Transparent
    ), typography = typography, content = content)
}

@Composable
internal fun RogConsoleHeader(model: String, ready: Boolean, status: String) {
    Column(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(Color(0xFF261018), Color(0xFF111722))))
        .padding(horizontal = 18.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("ROG / HAIL", color = RogRed, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("COMMAND CENTER", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(model, color = muted, style = MaterialTheme.typography.bodySmall)
            }
            Text(if (ready) "SHIZUKU READY" else status, color = if (ready) RogGreen else RogAmber,
                style = MaterialTheme.typography.labelSmall)
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(2.dp).background(Brush.horizontalGradient(listOf(RogRed, RogCyan, Color.Transparent))))
    }
}

@Composable
internal fun RogSectionTitle(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = RogCyan, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp, fontSize = 12.sp)
        Text(description, color = muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun RogConsoleCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().background(graphite, shape).border(1.dp, edge, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
internal fun RogMetric(label: String, value: String, detail: String, accent: Color,
    modifier: Modifier = Modifier, percent: Int? = null) {
    val shape = RoundedCornerShape(12.dp)
    Column(modifier.fillMaxWidth().background(graphite, shape).border(1.dp, edge, shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(detail, color = muted, style = MaterialTheme.typography.bodySmall)
        if (percent != null) {
            Box(Modifier.fillMaxWidth().height(5.dp).background(edge, RoundedCornerShape(4.dp))) {
                Box(Modifier.fillMaxWidth(percent.coerceIn(0, 100) / 100f).fillMaxHeight().background(accent, RoundedCornerShape(4.dp)))
            }
        }
    }
}

@Composable
internal fun RogTrend(label: String, samples: List<Float?>, color: Color, selectedIndex: Int? = null) {
    val values = samples.filterNotNull()
    Text(label, color = muted, style = MaterialTheme.typography.labelSmall)
    if (values.size < 2) { Text("Collecting measurements…"); return }
    val min = values.minOrNull() ?: 0f
    val max = values.maxOrNull() ?: min
    Canvas(Modifier.fillMaxWidth().height(76.dp)) {
        repeat(3) { i ->
            val y = size.height * i / 2f
            drawLine(edge, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
        val range = (max - min).coerceAtLeast(1f)
        fun point(i: Int, v: Float) = Offset(size.width * i / (samples.size - 1).coerceAtLeast(1),
            size.height - size.height * (v - min) / range)
        samples.zipWithNext().forEachIndexed { i, (a, b) ->
            if (a != null && b != null) drawLine(color, point(i, a), point(i + 1, b), strokeWidth = 3.dp.toPx())
        }
        if (selectedIndex != null && selectedIndex in samples.indices) {
            val x = size.width * selectedIndex / (samples.size - 1).coerceAtLeast(1)
            drawLine(color.copy(alpha = 0.55f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
            samples[selectedIndex]?.let { drawCircle(color, radius = 4.dp.toPx(), center = point(selectedIndex, it)) }
        }
    }
    Text("Min $min · Max $max", style = MaterialTheme.typography.labelSmall, color = muted)
}

