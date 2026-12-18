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
    @Test fun ai2501InventoryPreservesScalingLimitsAndFractionalClocks() {
        val domains = RogClockInventory.parse("""
            Firmware: asus/WWAI2501/ASUSAI2501:16/BQ2A.250525.001/36.0810.1810.96:user/release-keys
            Privilege: 2000
            CPU policy0 (kHz)
            affected_cpus=0 1 2 3 4 5
            cpuinfo_min_freq=384000
            cpuinfo_max_freq=3532800
            scaling_cur_freq=2400000
            scaling_min_freq=556800
            scaling_max_freq=2400000
            scaling_available_frequencies=384000 556800 748800 3532800
            scaling_available_governors=walt conservative powersave performance schedutil
            scaling_governor=walt
            max-frequency file: restricted or absent
            CPU policy6 (kHz)
            affected_cpus=6 7
            cpuinfo_min_freq=1017600
            cpuinfo_max_freq=4320000
            scaling_min_freq=1017600
            scaling_max_freq=2841600
            max-frequency file: restricted or absent
            GPU (Hz)
            max-frequency file: restricted or absent
            Inventory only. No frequency, voltage, thermal or governor writes performed.
        """.trimIndent())
        assertEquals(listOf(0, 1, 2, 3, 4, 5), domains[0].affectedCpus)
        assertEquals(556800L, domains[0].scalingMinKhz)
        assertEquals(2400000L, domains[0].scalingMaxKhz)
        assertEquals("556.8", RogClockInventory.formatKhz(domains[0].availableKhz[1]))
        assertEquals(listOf(6, 7), domains[1].affectedCpus)
        assertEquals(2841600L, domains[1].scalingMaxKhz)
        assertEquals(68, RogClockInventory.capPercent(domains[0]))
        assertEquals(66, RogClockInventory.capPercent(domains[1]))
        assertEquals(null, RogClockInventory.capPercent(domains[2]))
        assertEquals(null, RogClockInventory.capPercent(domains[0].copy(scalingMaxKhz = 4000000L)))
        assertFalse(domains[2].writable)
        assertEquals(null, domains[2].maxMhz)
    }
}

