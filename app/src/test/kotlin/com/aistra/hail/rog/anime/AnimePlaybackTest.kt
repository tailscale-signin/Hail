package com.aistra.hail.rog.anime

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AnimePlaybackTest {
    private class Fake : AnimePlayback.Transport {
        val sequences = mutableListOf<Long>()
        var closeCount = 0
        var failAt = -1L
        var opens = 0
        override suspend fun open(): Boolean { opens++; return true }
        override suspend fun send(packet: AnimePlayback.Packet): AnimePlayback.Ack {
            sequences += packet.sequence
            return AnimePlayback.Ack(packet.sequence, packet.sequence != failAt)
        }
        override suspend fun close(): Boolean { closeCount++; return true }
    }

    @Test fun deduplicatesStaticFramesAndCleansUp() = runBlocking {
        var time = 0L
        val fake = Fake()
        val result = AnimePlayback.run(AnimeConfig(fps = 25, artworkMode = ArtworkMode.PULSE), fake, 1000,
            now = { time }, sleep = { time += it })
        assertEquals(AnimePlayback.Stop.COMPLETE, result.stop)
        assertEquals(1, result.sent)
        assertEquals(24, result.duplicates)
        assertEquals(0L, result.skipped)
        assertEquals(1, fake.closeCount)
        assertTrue(result.restorationConfirmed)
    }

    @Test fun missedSlotsAreDroppedNotReplayed() = runBlocking {
        var time = 0L
        val fake = Fake()
        val result = AnimePlayback.run(AnimeConfig(fps = 50), fake, 250,
            now = { time }, sleep = { time += it + 40 })
        assertTrue(result.skipped > 0)
        assertTrue(fake.sequences.zipWithNext().all { (a, b) -> b > a })
        assertEquals(1, fake.closeCount)
    }

    @Test fun failedAcknowledgementEndsSessionWithoutReplay() = runBlocking {
        var time = 0L
        val fake = Fake().apply { failAt = 0 }
        val result = AnimePlayback.run(AnimeConfig(), fake, 1000, now = { time }, sleep = { time += it })
        assertEquals(AnimePlayback.Stop.DELIVERY_FAILED, result.stop)
        assertEquals(listOf(0L), fake.sequences)
        assertEquals(0, result.sent)
        assertEquals(1, fake.closeCount)
    }

    @Test fun thermalStopPreventsAnyTransportAdmission() = runBlocking {
        val fake = Fake()
        val result = AnimePlayback.run(AnimeConfig(), fake, 1000, now = { 0L }, sleep = {},
            thermalSafe = { false })
        assertEquals(AnimePlayback.Stop.THERMAL, result.stop)
        assertEquals(0, fake.opens)
        assertTrue(fake.sequences.isEmpty())
    }

    @Test fun loopbackRejectsOutOfOrderPackets() = runBlocking {
        val transport = AnimePlayback.Loopback()
        assertTrue(transport.open())
        val frame = ByteArray(AnimePlayback.PIXELS)
        assertTrue(transport.send(AnimePlayback.Packet(2, frame)).accepted)
        assertFalse(transport.send(AnimePlayback.Packet(1, frame)).accepted)
        assertTrue(transport.close())
        assertFalse(transport.send(AnimePlayback.Packet(3, frame)).accepted)
    }
}
