package com.aistra.hail.rog.anime

/** Measures local logical-frame rendering only, never claims physical LED throughput. */
internal object AnimeRenderBenchmark {
    data class Result(val frames: Int, val elapsedNanos: Long, val unique: Int, val p95Nanos: Long) {
        val fps get() = frames * 1_000_000_000.0 / elapsedNanos.coerceAtLeast(1)
        val p95Millis get() = p95Nanos / 1_000_000.0
        val duplicatePercent get() = (frames - unique) * 100.0 / frames
    }

    fun run(config: AnimeConfig, clock: () -> Long = System::nanoTime,
            checkActive: () -> Unit = {}): Result {
        val frames = config.frames.coerceIn(10, 200)
        val target = ByteArray(AnimeRenderer.COLS * AnimeRenderer.ROWS)
        val previous = ByteArray(target.size)
        repeat(8) { checkActive(); AnimeRenderer.frame(config, it, target) }
        val times = LongArray(frames)
        var unique = 0
        val start = clock()
        for (i in 0 until frames) {
            checkActive()
            val before = clock()
            AnimeRenderer.frame(config, i, target)
            times[i] = (clock() - before).coerceAtLeast(0)
            if (i == 0 || !target.contentEquals(previous)) {
                unique++
                target.copyInto(previous)
            }
        }
        val elapsed = (clock() - start).coerceAtLeast(1)
        times.sort()
        return Result(frames, elapsed, unique, times[((frames * 95 + 99) / 100 - 1).coerceIn(0, frames - 1)])
    }
}
