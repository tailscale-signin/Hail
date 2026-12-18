package com.aistra.hail.rog.power

import com.aistra.hail.rog.RogNativeMode
import org.junit.Assert.*
import org.junit.Test

class AsusSelectorPolicyTest {
    @Test fun recognizesCapturedModesAndPartialTransitions() {
        val dynamic = AsusSelectorPolicy.Selectors(9, 9, 0)
        val ultra = AsusSelectorPolicy.Selectors(11, 11, 0)
        val partial = AsusSelectorPolicy.Selectors(11, 9, 0)
        assertEquals(RogNativeMode.DYNAMIC, dynamic.mode)
        assertEquals(RogNativeMode.ULTRA_DURABLE, ultra.mode)
        assertNull(partial.mode)
        assertTrue(partial.permits(9, 11))
        assertFalse(partial.permits(9, 5))
    }

    @Test fun manualXAndUnknownGameStateBlockAllWrites() {
        for (state in listOf(
            AsusSelectorPolicy.Selectors(5, 5, 1),
            AsusSelectorPolicy.Selectors(11, 5, 0),
            AsusSelectorPolicy.Selectors(9, 9, 1),
            AsusSelectorPolicy.Selectors(9, 9, null),
            AsusSelectorPolicy.Selectors(null, 9, 0)
        )) {
            assertFalse(state.permits(9, 11))
        }
        assertEquals(RogNativeMode.X_MODE, AsusSelectorPolicy.Selectors(5, 5, 1).mode)
    }
}
