package com.aistra.hail.rog.anime

/** Driver-neutral playback protocol. Logical frames are not an ASUS wire format.
 * No production hardware transport is registered until the native protocol is verified.
 */
internal object AnimePlayback {
    const val PIXELS = AnimeRenderer.COLS * AnimeRenderer.ROWS
    const val MAX_SESSION_MS = 10_000L

    data class Packet(val sequence: Long, val pixels: ByteArray) {
        init { require(sequence >= 0 && pixels.size == PIXELS && pixels.all { it.toInt() in 0..15 }) }
    }
    data class Ack(val sequence: Long, val accepted: Boolean)
    interface Transport {
        suspend fun open(): Boolean
        suspend fun send(packet: Packet): Ack
        suspend fun close(): Boolean
    }
    enum class Stop { COMPLETE, CANCELLED, THERMAL, OPEN_FAILED, DELIVERY_FAILED, CLOCK_FAILED }
    data class Report(val stop: Stop, val sent: Int, val duplicates: Int, val skipped: Long,
                      val restorationConfirmed: Boolean, val elapsedMs: Long)

    /**
     * A session owns its transport exclusively. Every packet must be acknowledged;
     * an ambiguous delivery ends the session and is never replayed. Cleanup is attempted
     * even if admission or delivery fails. The real transport must implement its own
     * qualified native restoration and bounded calls.
     */
    suspend fun run(config: AnimeConfig, transport: Transport, durationMs: Long,
                    now: () -> Long, sleep: suspend (Long) -> Unit,
                    allowed: () -> Boolean = { true }, thermalSafe: () -> Boolean = { true }): Report {
        require(durationMs in 1..MAX_SESSION_MS)
        val start = now()
        var previousClock = start
        var sent = 0
        var duplicates = 0
        var skipped = 0L
        var lastSequence = -1L
        var lastFrame: ByteArray? = null
        var stop = Stop.OPEN_FAILED
        var restored = false
        try {
            if (!allowed()) stop = Stop.CANCELLED
            else if (!thermalSafe()) stop = Stop.THERMAL
            else if (transport.open()) {
                stop = Stop.COMPLETE
                while (true) {
                    if (!allowed()) { stop = Stop.CANCELLED; break }
                    if (!thermalSafe()) { stop = Stop.THERMAL; break }
                    val clock = now()
                    if (clock < previousClock || clock < start) { stop = Stop.CLOCK_FAILED; break }
                    previousClock = clock
                    val elapsed = clock - start
                    if (elapsed >= durationMs) break
                    val sequence = elapsed * config.fps / 1000
                    if (sequence > lastSequence) {
                        skipped += (sequence - lastSequence - 1).coerceAtLeast(0)
                        val frame = AnimeRenderer.frame(config, (sequence % config.frames).toInt())
                        if (lastFrame?.contentEquals(frame) == true) {
                            duplicates++
                        } else {
                            if (!allowed()) { stop = Stop.CANCELLED; break }
                            if (!thermalSafe()) { stop = Stop.THERMAL; break }
                            val ack = transport.send(Packet(sequence, frame.copyOf()))
                            if (!ack.accepted || ack.sequence != sequence) {
                                stop = Stop.DELIVERY_FAILED; break
                            }
                            sent++
                            lastFrame = frame
                        }
                        lastSequence = sequence
                    }
                    val next = ((sequence + 1) * 1000 + config.fps - 1) / config.fps
                    sleep((next - (now() - start)).coerceIn(1, 1000))
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (stop != Stop.OPEN_FAILED) stop = Stop.DELIVERY_FAILED
        } finally {
            restored = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    kotlinx.coroutines.withTimeoutOrNull(2_000) { transport.close() } == true
                } catch (_: Exception) { false }
            }
        }
        return Report(stop, sent, duplicates, skipped, restored, (now() - start).coerceAtLeast(0))
    }

    /** Local loopback only. Holds at most one frame, checks sequence and values, never touches device I/O. */
    class Loopback : Transport {
        private var opened = false
        private var sequence = -1L
        private var last: ByteArray? = null
        override suspend fun open(): Boolean {
            if (opened) return false
            opened = true; sequence = -1; last = null
            return true
        }
        override suspend fun send(packet: Packet): Ack {
            if (!opened || packet.sequence <= sequence || packet.pixels.any { it.toInt() !in 0..15 })
                return Ack(packet.sequence, false)
            sequence = packet.sequence
            last = packet.pixels.copyOf()
            return Ack(sequence, true)
        }
        override suspend fun close(): Boolean {
            opened = false; sequence = -1; last = null
            return true
        }
    }
}
