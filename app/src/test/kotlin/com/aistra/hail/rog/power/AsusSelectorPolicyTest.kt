package com.aistra.hail.rog.power

import com.aistra.hail.rog.RogNativeMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsusSelectorPolicyTest {
    @Test fun onlyConsistentDynamicModeCanBeLeased() {
        assertTrue(AsusSelectorPolicy.mayAcquire("9", RogNativeMode.DYNAMIC))
        assertFalse(AsusSelectorPolicy.mayAcquire("9", null))
        assertFalse(AsusSelectorPolicy.mayAcquire("5", RogNativeMode.X_MODE))
        assertFalse(AsusSelectorPolicy.mayAcquire("11", RogNativeMode.ULTRA_DURABLE))
        assertFalse(AsusSelectorPolicy.mayAcquire("9", RogNativeMode.X_MODE))
    }
}
