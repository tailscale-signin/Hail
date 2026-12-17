package com.aistra.hail.rog

import org.junit.Assert.*
import org.junit.Test

class RogDeviceTest {
    @Test fun manufacturerGateAcceptsAsusOnly() {
        listOf("ASUS", "asus", "AsUs", " ASUS ").forEach {
            assertTrue(RogDevice.isAsusManufacturer(it))
        }
        listOf("", "Google", "Samsung", "Xiaomi", "NotASUS", "ASUS-compatible").forEach {
            assertFalse(RogDevice.isAsusManufacturer(it))
        }
    }
}
