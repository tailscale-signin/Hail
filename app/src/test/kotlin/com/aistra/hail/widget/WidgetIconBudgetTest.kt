package com.aistra.hail.widget

import org.junit.Assert.*
import org.junit.Test

class WidgetIconBudgetTest {
    @Test fun oversizedOrReusedSourceFitsTheCellAndByteLimit() {
        for ((width, height) in listOf(4096 to 4096, 4096 to 48, 1 to Int.MAX_VALUE,
            Int.MAX_VALUE to Int.MAX_VALUE, 512 to 512, 192 to 192)) {
            val size = requireNotNull(WidgetIconBudget.fit(width, height, 256))
            assertTrue(size.width in 1..256)
            assertTrue(size.height in 1..256)
            assertTrue(size.argbBytes <= WidgetIconBudget.MAX_BYTES)
            assertTrue(size.width <= width && size.height <= height)
        }
    }

    @Test fun visibleSizeIsRespectedWithoutUpsamplingOrDistortingNormalIcons() {
        assertEquals(WidgetIconBudget.Size(144, 72), WidgetIconBudget.fit(400, 200, 144))
        assertEquals(WidgetIconBudget.Size(32, 16), WidgetIconBudget.fit(32, 16, 144))
        assertEquals(WidgetIconBudget.Size(132, 132), WidgetIconBudget.fit(512, 512, 132))
        assertNull(WidgetIconBudget.fit(0, 100, 144))
        assertNull(WidgetIconBudget.fit(100, -1, 144))
    }
}
