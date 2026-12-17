package com.aistra.hail.rog

import org.junit.Assert.*
import org.junit.Test

class RogDiscoveryTest {
    private val id = RogDiscovery.Identity("test-firmware", 2000, 1)
    @Test fun parserRejectsUnknownAndDuplicateValues() {
        val result = RogDiscovery.parse("system:pass_through=0\nsystem:pass_through=1\nsystem:peak_refresh_rate=120.0\nsystem:x_mode=error\nprivate=123")
        assertEquals("unavailable", result["system:pass_through"])
        assertEquals("120.0", result["system:peak_refresh_rate"])
        assertEquals("unavailable", result["system:x_mode"])
        assertFalse(result.containsKey("private"))
    }

    @Test fun transitionsRequireRestorationAndSameIdentity() {
        fun s(value: String, identity: RogDiscovery.Identity = id) =
            RogDiscovery.Snapshot(identity, mapOf("system:pass_through" to value))
        assertEquals(listOf("system:pass_through"), RogDiscovery.transitions(s("0"), s("1"), s("0")).map { it.key })
        assertTrue(RogDiscovery.transitions(s("0"), s("1"), s("1")).isEmpty())
        assertTrue(RogDiscovery.transitions(s("0"), s("1"), s("0", id.copy(generation = 2))).isEmpty())
        assertTrue(RogDiscovery.transitions(s("unavailable"), s("1"), s("unavailable")).isEmpty())
    }

    @Test fun dynamicClockIsNotAControlCandidate() {
        fun s(value: String) = RogDiscovery.Snapshot(id, mapOf("node:gpu_clock" to value))
        assertTrue(RogDiscovery.transitions(s("100"), s("200"), s("100")).isEmpty())
    }
}
