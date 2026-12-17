package com.aistra.hail.rog.anime

import kotlin.math.*

/** Logical artwork grid, NOT the physical ASUS LED wiring or resolution. */
internal enum class AnimeEffect(val label: String) {
    REACTOR("Arc reactor"), MATRIX("Matrix rain"), WARP("Hyperspace"),
    RADAR("Cyber radar"), WAVE("Energy waveform"), HELIX("DNA reactor"),
    EYES("Cybernetic eyes"), LIGHTNING("Lightning"), ORBIT("Particle orbit")
}

internal enum class ArtworkMode { PROCEDURAL, OVERLAY, PULSE }

internal data class AnimeConfig(
    val effect: AnimeEffect = AnimeEffect.REACTOR,
    val fps: Int = 25,
    val cycles: Int = 1,
    val brightness: Int = 80,
    val duration: Int = 2,
    val artworkMode: ArtworkMode = ArtworkMode.PROCEDURAL,
    val pixels: String = ""
) {
    init {
        require(fps in FPS && cycles in 1..4 && brightness in 10..100 && duration in 1..4)
        require(AnimeArtwork.valid(pixels))
    }
    val frames get() = fps * duration
    val delayCs get() = 100 / fps
    companion object {
        val FPS = listOf(10, 20, 25, 50)
        const val LOOP_SECONDS = 2
        fun parse(value: String): AnimeConfig? = runCatching {
            val fields = value.split(',')
            require(fields.size == 4 || fields.size == 7)
            AnimeConfig(AnimeEffect.valueOf(fields[0]), fields[1].toInt(), fields[2].toInt(), fields[3].toInt(),
                fields.getOrNull(4)?.toInt() ?: 2,
                fields.getOrNull(5)?.let(ArtworkMode::valueOf) ?: ArtworkMode.PROCEDURAL,
                fields.getOrNull(6).orEmpty())
        }.getOrNull()
    }
    fun serialize() = "${effect.name},$fps,$cycles,$brightness,$duration,${artworkMode.name},$pixels"
}

internal object AnimeRenderer {
    const val COLS = 27
    const val ROWS = 25
    const val LEVELS = 16
    private const val TAU = 2.0 * PI
    private fun wrap(value: Double): Double = value - floor(value)
    private fun glow(distance: Double, width: Double): Double =
        exp(-distance * distance / (width * width))

    /** Periodic deterministic frames, no allocations per pixel and no hardware side effects. */
    fun frame(config: AnimeConfig, index: Int, target: ByteArray = ByteArray(COLS * ROWS)): ByteArray {
        require(target.size == COLS * ROWS)
        val t = ((index % config.frames + config.frames) % config.frames).toDouble() / config.frames
        val phase = TAU * t * config.cycles
        for (y in 0 until ROWS) for (x in 0 until COLS) {
            val xx = x - (COLS - 1) / 2.0
            val yy = y - (ROWS - 1) / 2.0
            val radius = hypot(xx, yy)
            val angle = atan2(yy, xx)
            val value = when (config.effect) {
                AnimeEffect.REACTOR -> max(
                    glow(radius - 8.5 - .8 * sin(phase), .8) * (.25 + .75 * max(0.0, cos(5 * angle - phase)).pow(2)),
                    max(glow(radius - 4.0, .65) * (.5 + .5 * cos(3 * angle + phase)),
                        glow(radius, 2.2) * (.6 + .4 * sin(phase)))
                )
                AnimeEffect.MATRIX -> {
                    val head = wrap(t * config.cycles + x * .61803398875) * (ROWS + 8)
                    val d = wrap((head - y) / (ROWS + 8)) * (ROWS + 8)
                    if (d < 7) (1 - d / 7).pow(1.4) else 0.0
                }
                AnimeEffect.WARP -> {
                    val ray = max(0.0, cos(12 * angle)).pow(10)
                    ray * max(0.0, cos(radius * 1.35 - phase * 3)).pow(5) * (radius / 17).coerceAtMost(1.0)
                }
                AnimeEffect.RADAR -> {
                    val d = wrap((phase - angle) / TAU) * TAU
                    max(glow(radius - 10.5, .5) * .45, if (radius < 10.5) exp(-d * 2.5) else 0.0)
                }
                AnimeEffect.WAVE -> glow(yy - 6 * sin(xx * .4 - phase), .85)
                AnimeEffect.HELIX -> {
                    val s = 7 * sin(yy * .43 - phase)
                    max(max(glow(xx - s, .65), glow(xx + s, .65)),
                        if (y % 4 == 0 && abs(xx) < abs(s)) .35 else 0.0)
                }
                AnimeEffect.EYES -> {
                    val blink = .8 + 2.7 * (1 - max(0.0, cos(phase)).pow(18))
                    val eyeX = abs(xx) - 6
                    val outer = sqrt((eyeX / 4.5).pow(2) + (yy / blink).pow(2))
                    if (outer < 1) max(.25, glow(eyeX - 1.4 * sin(phase), 1.2)) else 0.0
                }
                AnimeEffect.LIGHTNING -> {
                    val bolt = 2.5 * sin(y * .8 + phase) + 1.1 * sin(y * 2.1 - phase * 2)
                    max(glow(xx - bolt, .75), glow(xx + 5 - bolt * .65, .45) * .35)
                }
                AnimeEffect.ORBIT -> {
                    val orbit = max(0.0, cos(6 * angle - phase)).pow(10)
                    max(glow(radius - 9, .9) * orbit, glow(radius - 5, .8) * max(0.0, cos(3 * angle + phase)).pow(8))
                }
            }
            val i = y * COLS + x
            val art = AnimeArtwork.level(config.pixels, i) / 15.0
            val blended = when (config.artworkMode) {
                ArtworkMode.PROCEDURAL -> value
                ArtworkMode.OVERLAY -> max(value, art)
                ArtworkMode.PULSE -> art * (.55 + .45 * cos(phase))
            }
            target[i] = (blended.coerceIn(0.0, 1.0) * (LEVELS - 1) * config.brightness / 100.0)
                .roundToInt().coerceIn(0, LEVELS - 1).toByte()
        }
        return target
    }
}
