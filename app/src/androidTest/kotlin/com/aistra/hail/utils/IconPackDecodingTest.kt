package com.aistra.hail.utils

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IconPackDecodingTest {
    @Test fun drawableIconsAreRenderedWithinTheirRequestedPixelBudget() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (size in listOf(24, 48, 96)) {
            val bitmap = requireNotNull(IconPack.decodeIcon(context.resources, R.mipmap.ic_launcher, size))
            try {
                assertTrue(bitmap.width in 1..size)
                assertTrue(bitmap.height in 1..size)
                assertTrue(bitmap.byteCount <= size * size * 4)
            } finally { bitmap.recycle() }
        }
    }

    @Test fun cacheBudgetRemainsBoundedOnLargeHeaps() {
        assertEquals(4096, AppIconCache.iconBudgetKiB(64L * 1024 * 1024))
        assertEquals(16 * 1024, AppIconCache.iconBudgetKiB(1024L * 1024 * 1024))
    }
}
