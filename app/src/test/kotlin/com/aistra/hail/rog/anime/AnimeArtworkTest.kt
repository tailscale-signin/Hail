package com.aistra.hail.rog.anime

import org.junit.Assert.*
import org.junit.Test

class AnimeArtworkTest {
    @Test fun pixelPaintMirrorUndoRepresentationAndInversion() {
        val art = AnimeArtwork.paint("", 2, 3, 12, true)
        assertTrue(AnimeArtwork.valid(art))
        assertEquals(12, AnimeArtwork.level(art, 3 * AnimeRenderer.COLS + 2))
        assertEquals(12, AnimeArtwork.level(art, 3 * AnimeRenderer.COLS + AnimeRenderer.COLS - 3))
        assertEquals(art, AnimeArtwork.invert(AnimeArtwork.invert(art)))
        assertEquals(art, AnimeArtwork.paint(art, -1, 3, 15, true))
    }

    @Test fun projectRoundTripAndLegacyCompatibility() {
        val art = AnimeArtwork.paint("", 0, 0, 15, false)
        val config = AnimeConfig(duration = 4, fps = 50, artworkMode = ArtworkMode.PULSE, pixels = art)
        assertEquals(config, AnimeConfig.parse(config.serialize()))
        assertEquals(200, config.frames)
        assertEquals(AnimeConfig(), AnimeConfig.parse("REACTOR,25,1,80"))
        assertNull(AnimeConfig.parse("REACTOR,25,1,80,4,PULSE,invalid"))
        assertNull(AnimeConfig.parse("REACTOR,25,1,80,9,PROCEDURAL,"))
    }

    @Test fun customPulseRespectsBrightnessAndLoops() {
        val art = AnimeArtwork.paint("", 0, 0, 15, false)
        val config = AnimeConfig(brightness = 100, artworkMode = ArtworkMode.PULSE, pixels = art)
        val first = AnimeRenderer.frame(config, 0)
        assertEquals(15, first[0].toInt())
        assertTrue(first.drop(1).all { it.toInt() == 0 })
        assertTrue(AnimeRenderer.frame(config, config.frames / 2)[0].toInt() < 15)
        assertArrayEquals(first, AnimeRenderer.frame(config, config.frames))
    }

    @Test fun longestFastestGifStaysUnderBudget() {
        val bytes = AnimeGif.encode(AnimeConfig(fps = 50, duration = 4))
        assertTrue(bytes.size < AnimeGif.MAX_BYTES)
    }
}
