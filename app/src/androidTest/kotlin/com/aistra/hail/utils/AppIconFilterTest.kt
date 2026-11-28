package com.aistra.hail.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.widget.ImageView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppIconFilterTest {
    @Test fun frozenIconsStayInTheDarkGreyBandWithEitherPreference() = onMainThread {
        val view = ImageView(InstrumentationRegistry.getInstrumentation().targetContext)
        val pixels = (0..255).map { Color.rgb(it, it, it) } +
            listOf(Color.RED, Color.GREEN, Color.BLUE, Color.CYAN, Color.MAGENTA, Color.YELLOW)
        val source = bitmap(pixels)
        var previous: IntArray? = null
        for (grayscale in listOf(false, true)) {
            AppIconCache.applyFilter(view, grayscale, darken = true)
            val result = render(source, view)
            assertEquals(13, Color.red(result[0]))
            assertEquals(128, Color.red(result[255]))
            result.forEach { pixel ->
                assertEquals(255, Color.alpha(pixel))
                assertEquals(Color.red(pixel), Color.green(pixel))
                assertEquals(Color.red(pixel), Color.blue(pixel))
                assertTrue("Frozen luminance must remain in 13..128", Color.red(pixel) in 13..128)
            }
            for (index in 1..255) {
                assertTrue(Color.red(result[index]) >= Color.red(result[index - 1]))
            }
            previous?.let { assertArrayEquals(it, result) }
            previous = result
        }
        source.recycle()
    }

    @Test fun filteringPreservesAlphaAndCachedPixelsAndRebindingRestoresActiveColours() = onMainThread {
        val view = ImageView(InstrumentationRegistry.getInstrumentation().targetContext)
        val pixels = listOf(Color.TRANSPARENT, Color.argb(64, 64, 128, 192),
            Color.argb(128, 255, 0, 0), Color.RED, Color.WHITE, Color.BLACK)
        val source = bitmap(pixels)
        val original = read(source)
        AppIconCache.applyFilter(view, grayscale = false, darken = true)
        val frozen = render(source, view)
        original.indices.forEach { index ->
            assertEquals(Color.alpha(original[index]), Color.alpha(frozen[index]))
        }
        assertArrayEquals("Filtering must not alter the reusable icon bitmap", original, read(source))

        // The same recycled ImageView must regain the original coloured icon.
        AppIconCache.applyFilter(view, grayscale = false, darken = false)
        assertNull(view.colorFilter)
        assertArrayEquals(original, render(source, view))

        // A separate grayscale-only request keeps its original full tonal range.
        AppIconCache.applyFilter(view, grayscale = true, darken = false)
        val grayscale = render(source, view)
        assertEquals(Color.WHITE, grayscale[4])
        assertEquals(Color.BLACK, grayscale[5])
        source.recycle()
    }

    private fun onMainThread(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private fun bitmap(pixels: List<Int>) = Bitmap.createBitmap(pixels.size, 1, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels.toIntArray(), 0, pixels.size, 0, 0, pixels.size, 1)
    }

    private fun render(source: Bitmap, view: ImageView): IntArray {
        val result = Bitmap.createBitmap(source.width, 1, Bitmap.Config.ARGB_8888)
        Canvas(result).drawBitmap(source, 0f, 0f, Paint().apply { colorFilter = view.colorFilter })
        return read(result).also { result.recycle() }
    }

    private fun read(bitmap: Bitmap) = IntArray(bitmap.width).apply {
        bitmap.getPixels(this, 0, size, 0, 0, size, 1)
    }
}
