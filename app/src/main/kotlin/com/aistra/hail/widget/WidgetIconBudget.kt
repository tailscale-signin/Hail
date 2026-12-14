package com.aistra.hail.widget

import kotlin.math.sqrt

/** A collection cell carries one small bitmap; the whole catalogue is never in one update. */
internal object WidgetIconBudget {
    const val MAX_BYTES = 128 * 1024
    private const val MAX_EDGE = 256
    data class Size(val width: Int, val height: Int) {
        val argbBytes: Long get() = width.toLong() * height * 4
    }

    fun edge(requested: Int): Int = requested.coerceIn(1, MAX_EDGE)

    fun fit(width: Int, height: Int, requestedEdge: Int): Size? {
        if (width <= 0 || height <= 0) return null
        val pixelScale = sqrt(MAX_BYTES.toDouble() / (width.toDouble() * height * 4))
        val scale = minOf(1.0, edge(requestedEdge).toDouble() / maxOf(width, height), pixelScale)
        return Size((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
    }
}
