package com.aistra.hail.rog.anime

import org.junit.Assert.*
import org.junit.Test

class AnimeNativeStateTest {
    @Test fun parseKeepsOnlyNumericRelevantUniqueKeys() {
        val values = AnimeNativeState.parse("system:anime_enabled=1\nsecure:android_id=123\n" +
            "global:aura_level=4\nglobal:aura_level=8\nsystem:rear_led=private\nsystem:matrix_brightness=12.5")
        assertEquals(mapOf("system:anime_enabled" to "1", "system:matrix_brightness" to "12.5"), values)
    }

    @Test fun compareRejectsMissingRestorationAndIdentityChange() {
        val id = AnimeHardwareDiscovery.Identity("test", 2000, 1)
        fun sample(value: String, identity: AnimeHardwareDiscovery.Identity = id) =
            AnimeNativeState.Capture(identity, mapOf("system:anime_enabled" to value))
        assertEquals(1, AnimeNativeState.compare(sample("0"), sample("1"), sample("0")).size)
        assertTrue(AnimeNativeState.compare(sample("0"), sample("1"), sample("1")).isEmpty())
        assertTrue(AnimeNativeState.compare(sample("0"), sample("1"), sample("0", id.copy(generation = 2))).isEmpty())
    }

    @Test fun benchmarkCountsConsecutiveDuplicateFrames() {
        var tick = 0L
        val result = AnimeRenderBenchmark.run(AnimeConfig(artworkMode = ArtworkMode.PULSE),
            clock = { tick += 1000; tick })
        assertEquals(50, result.frames)
        assertEquals(1, result.unique)
        assertTrue(result.fps > 0)
        assertEquals(98.0, result.duplicatePercent, .001)
    }
}
