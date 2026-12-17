package com.aistra.hail.rog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RogTelemetryTest {
    @Test fun clocksUseKnownUnitsAndRejectInvalidValues() {
        val clocks = RogTelemetry.parse("""
            cpu:policy0=1200000
            cpu:policy4=2400000
            gpu:kgsl_hz=903000000
            cpu:policy8=bad
            gpu:unknown=999999999
            cpu:policy9=99999999999999
        """.trimIndent())
        assertEquals(2400L, clocks.cpuMhz)
        assertEquals(903L, clocks.gpuMhz)
        assertEquals(RogTelemetry.Clocks(null, null), RogTelemetry.parse("unavailable"))
    }

    @Test fun inventorySeparatesCpuAndGpuUnitsAndWriteEvidence() {
        val domains = RogClockInventory.parse("""
            CPU policy0 (kHz)
            cpuinfo_min_freq=300000
            cpuinfo_max_freq=2400000
            scaling_cur_freq=1200000
            scaling_available_frequencies=300000 1200000 2400000
            scaling_available_governors=schedutil performance
            scaling_governor=schedutil
            max-frequency file: shell-writable (not qualified)
            GPU (Hz)
            devfreq/min_freq=200000000
            devfreq/max_freq=900000000
            gpuclk=600000000
            devfreq/governor=msm-adreno-tz
            max-frequency file: restricted or absent
        """.trimIndent())
        assertEquals(2, domains.size)
        assertEquals(listOf(300L, 1200L, 2400L), domains[0].availableMhz)
        assertEquals(listOf("schedutil", "performance"), domains[0].governors)
        assertEquals(900L, domains[1].maxMhz)
        assertEquals(600L, domains[1].currentMhz)
        assertFalse(domains[1].writable)
    }
}
