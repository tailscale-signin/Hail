package com.aistra.hail.rog.anime

/** Immutable grayscale logical artwork. Empty string means a blank canvas. */
internal object AnimeArtwork {
    const val SIZE = AnimeRenderer.COLS * AnimeRenderer.ROWS
    private const val HEX = "0123456789abcdef"

    fun valid(value: String): Boolean = value.isEmpty() ||
        value.length == SIZE && value.all { it in HEX }
    fun level(value: String, index: Int): Int =
        if (index in 0 until SIZE && value.isNotEmpty()) HEX.indexOf(value[index]).coerceAtLeast(0) else 0

    fun paint(value: String, x: Int, y: Int, level: Int, mirror: Boolean): String {
        require(valid(value) && level in 0..15)
        if (x !in 0 until AnimeRenderer.COLS || y !in 0 until AnimeRenderer.ROWS) return value
        val pixels = if (value.isEmpty()) CharArray(SIZE) { '0' } else value.toCharArray()
        pixels[y * AnimeRenderer.COLS + x] = HEX[level]
        if (mirror) pixels[y * AnimeRenderer.COLS + AnimeRenderer.COLS - 1 - x] = HEX[level]
        return String(pixels)
    }

    fun fromLevels(read: (Int, Int) -> Int): String = buildString(SIZE) {
        for (y in 0 until AnimeRenderer.ROWS) for (x in 0 until AnimeRenderer.COLS)
            append(HEX[read(x, y).coerceIn(0, 15)])
    }

    fun invert(value: String): String {
        require(valid(value))
        return fromLevels { x, y -> 15 - level(value, y * AnimeRenderer.COLS + x) }
    }
}
