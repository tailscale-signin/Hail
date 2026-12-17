package com.aistra.hail.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargingPolicyTest {
    private val range = ChargingRange(40, 60)
    private fun decide(level: Int?, owns: Boolean = false, enabled: Boolean = true,
        wired: Boolean = true, boost: Boolean = false, healthy: Boolean = true,
        mode: ChargingMode = ChargingMode.RANGE) =
        ChargingPolicy.decide(enabled, wired, level, range, mode, boost, owns, healthy)

    @Test fun hysteresis() {
        assertEquals(ChargingAction.HOLD, decide(39))
        assertEquals(ChargingAction.HOLD, decide(59))
        assertEquals(ChargingAction.ENABLE, decide(60))
        assertEquals(ChargingAction.HOLD, decide(55, true))
        assertEquals(ChargingAction.RELEASE, decide(40, true))
        assertEquals(ChargingAction.HOLD, decide(40))
    }
    @Test fun failSafeAndOverride() {
        assertEquals(ChargingAction.RELEASE, decide(60, true, wired = false))
        assertEquals(ChargingAction.RELEASE, decide(60, true, enabled = false))
        assertEquals(ChargingAction.RELEASE, decide(60, true, boost = true))
        assertEquals(ChargingAction.RELEASE, decide(60, true, healthy = false))
        assertEquals(ChargingAction.RELEASE, decide(null, true))
        assertEquals(ChargingAction.HOLD, decide(100, boost = true))
        assertEquals(ChargingAction.HOLD, decide(101))
    }
    @Test fun alwaysRespectsLowerLimit() {
        assertEquals(ChargingAction.ENABLE, decide(41, mode = ChargingMode.ALWAYS))
        assertEquals(ChargingAction.HOLD, decide(40, mode = ChargingMode.ALWAYS))
        assertEquals(ChargingAction.RELEASE, decide(40, true, mode = ChargingMode.ALWAYS))
    }
    @Test fun differentialQualification() {
        val normal = ChargingObservation(0, true, 0)
        val bypass = ChargingObservation(1, true, 1)
        assertEquals(listOf(ChargingEndpoint.ASUS_SYSFS, ChargingEndpoint.PASS_THROUGH),
            ChargingQualification.candidates(normal, bypass, normal))
        assertEquals(listOf(ChargingEndpoint.PASS_THROUGH),
            ChargingQualification.candidates(normal.copy(writable = false), bypass, normal))
        assertTrue(ChargingQualification.candidates(normal, normal, normal).isEmpty())
        assertTrue(ChargingQualification.candidates(normal, bypass, bypass).isEmpty())
        assertTrue(ChargingQualification.candidates(ChargingObservation(null, false, null), bypass, normal).isEmpty())
    }
    @Test fun initialRangeIsOptInAndRespectsFloorAndSafety() {
        fun initial(level: Int, healthy: Boolean = true, wired: Boolean = true) =
            ChargingPolicy.decide(true, wired, level, range, ChargingMode.RANGE, false, false, healthy, true)
        assertEquals(ChargingAction.ENABLE, initial(52))
        assertEquals(ChargingAction.HOLD, initial(40))
        assertEquals(ChargingAction.HOLD, initial(52, healthy = false))
        assertEquals(ChargingAction.HOLD, initial(52, wired = false))
        assertEquals(ChargingAction.HOLD, decide(52))
    }
    @Test fun diagnosticsDistinguishReadOnlyAndUnknown() {
        assertTrue(ChargingObservation(0, false, null).summary().contains("read-only"))
        assertTrue(ChargingObservation(null, false, null, true, false).summary().contains("read denied"))
        assertTrue(ChargingObservation(null, false, null, false, false, null, "null").summary().contains("absent"))
        assertTrue(ChargingObservation(null, false, null, true, true, "2", "unexpected").summary().contains("unsupported value"))
    }
    @Test fun differentialDiscoveryRequiresReversibleTransition() {
        val off = mapOf("a" to "0", "b" to "0", "c" to "1", "d" to "0", "e" to "2")
        val on = mapOf("a" to "1", "b" to "1", "c" to "1", "e" to "3")
        val restored = mapOf("a" to "0", "b" to "1", "c" to "1", "d" to "0", "e" to "2")
        assertEquals(listOf("a: 0 -> 1 -> 0", "e: 2 -> 3 -> 2"),
            ChargingDifferential.reversibleChanges(off, on, restored))
        assertTrue(ChargingDifferential.reversibleChanges(off, emptyMap(), restored).isEmpty())
    }
    @Test(expected = IllegalArgumentException::class)
    fun invalidRange() { ChargingRange(60, 60) }
}
