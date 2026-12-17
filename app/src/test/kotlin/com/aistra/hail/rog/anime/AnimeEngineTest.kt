package com.aistra.hail.rog.anime

import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Test

class AnimeEngineTest {
    @Test fun everyEffectIsPeriodicDeterministicAndBounded() {
        AnimeEffect.entries.forEach { effect ->
            val config = AnimeConfig(effect, 25, 3, 75)
            val first = AnimeRenderer.frame(config, 0)
            assertArrayEquals(first, AnimeRenderer.frame(config, config.frames))
            assertArrayEquals(first, AnimeRenderer.frame(config, 0))
            assertTrue(first.all { it.toInt() in 0..11 })
            assertTrue((0 until config.frames).any { !first.contentEquals(AnimeRenderer.frame(config, it)) })
        }
    }
    @Test fun gifDecodesAllFramesAtExpectedDimensions() {
        val config = AnimeConfig(AnimeEffect.REACTOR, 10, 1, 100)
        val bytes = AnimeGif.encode(config)
        assertTrue(bytes.size < AnimeGif.MAX_BYTES)
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        try {
            ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { input ->
                reader.input = input
                assertEquals(config.frames, reader.getNumImages(true))
                val image = reader.read(0)
                assertEquals(266, image.width)
                assertEquals(247, image.height)
                val expected = AnimeRenderer.frame(config, 0)
                for (y in 0 until image.height step 7) for (x in 0 until image.width step 7) {
                    val index = y * AnimeRenderer.ROWS / image.height * AnimeRenderer.COLS +
                        x * AnimeRenderer.COLS / image.width
                    assertEquals(expected[index].toInt() * 17, image.getRGB(x, y) and 255)
                }
                assertNotNull(reader.read(config.frames - 1))
            }
        } finally { reader.dispose() }
    }
    @Test fun fastestExportRemainsWithinBudgetAndReportsCompletion() {
        var progress = 0
        val bytes = AnimeGif.encode(AnimeConfig(fps = 50), progress = { progress = it })
        assertTrue(bytes.size < AnimeGif.MAX_BYTES)
        assertEquals(100, progress)
        assertEquals(0x3B, bytes.last().toInt())
    }
    @Test fun configRejectsInvalidValues() {
        assertNull(AnimeConfig.parse("REACTOR,120,1,80"))
        assertNull(AnimeConfig.parse("UNKNOWN,25,1,80"))
        val config = AnimeConfig(AnimeEffect.HELIX, 50, 4, 10)
        assertEquals(config, AnimeConfig.parse(config.serialize()))
    }
    @Test fun discoveryFiltersErrorsAndBoundsOutput() {
        val lines = AnimeHardwareDiscovery.candidates("Android Binder services",
            "0 vendor.asus.anime\n1 unrelated\nPermission denied: asus\n0 vendor.asus.anime")
        assertEquals(listOf("0 vendor.asus.anime"), lines)
        assertEquals(80, AnimeHardwareDiscovery.candidates("LED class nodes",
            (1..100).joinToString("\n") { "led$it" }).size)
    }
}
