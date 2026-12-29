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
    @Test fun experimentalTestRejectsContradictoryOrMissingCurrent() {
        val normal = listOf(814, 770, 866)
        assertTrue(ChargingCurrentQualification.supportsBypass(normal, listOf(0, 25, -50)))
        assertTrue(!ChargingCurrentQualification.supportsBypass(normal, listOf(773, 731, 512)))
        assertTrue(!ChargingCurrentQualification.supportsBypass(normal, listOf(-270, -100, -80)))
        assertTrue(!ChargingCurrentQualification.supportsBypass(normal, listOf(0, 0, 51)))
        assertTrue(!ChargingCurrentQualification.supportsBypass(normal, listOf(0, null, 0)))
        assertTrue(!ChargingCurrentQualification.supportsBypass(normal, listOf(0, 0)))
        assertTrue(!ChargingCurrentQualification.supportsBypass(listOf(0, 0, 0), listOf(0, 0, 0)))
        assertTrue(!ChargingCurrentQualification.supportsBypass(listOf(99, 100, 110), listOf(0, 0, 0)))
        assertTrue(!ChargingCurrentQualification.supportsBypass(normal, listOf(0, Int.MIN_VALUE, 0)))
        assertTrue(ChargingCurrentQualification.assessment(normal, listOf(773, 731, 512)).contains("still reports charging"))
    }
    @Test fun provisionalOnMustActuallyChangeAnEligibleSelector() {
        val off = ChargingObservation(null, false, 1, globalMode = 0)
        val on = off.copy(globalMode = 1, rawGlobalMode = "1")
        assertTrue(!ChargingQualification.hasTransition(off, off, true))
        assertTrue(ChargingQualification.hasTransition(off, on, true))
        assertTrue(!ChargingQualification.hasTransition(off, on, false))
        assertTrue(!ChargingQualification.hasTransition(off, off.copy(globalMode = null), true))
        assertTrue(ChargingQualification.hasTransition(on, off, true))
        assertTrue(ChargingQualification.candidates(off, on, on, true).isEmpty())
    }
    @Test fun exactAsusProfileAndBothNativePolarities() {
        val normal = ChargingObservation(null, false, 1, globalMode = 1, nodeListed = true)
        val bypass = normal.copy(globalMode = 0, rawGlobalMode = "0")
        assertTrue(ChargingQualification.candidates(normal, bypass, normal).isEmpty())
        assertEquals(listOf(ChargingEndpoint.ASUS_GLOBAL_BYPASS_ZERO),
            ChargingQualification.candidates(normal, bypass, normal, allowAsusGlobal = true))
        assertEquals(listOf(ChargingEndpoint.ASUS_GLOBAL_BYPASS_ONE),
            ChargingQualification.candidates(bypass, normal, bypass, allowAsusGlobal = true))
        assertTrue(ChargingQualification.candidates(normal, normal, normal, true).isEmpty())
        assertTrue(ChargingQualification.candidates(normal, bypass, bypass, true).isEmpty())
        assertTrue(ChargingQualification.candidates(normal, bypass, normal.copy(globalMode = 2), true).isEmpty())
        val zero = ChargingEndpoint.ASUS_GLOBAL_BYPASS_ZERO
        assertEquals(1, zero.raw(0))
        assertEquals(0, zero.raw(1))
        assertEquals(0, zero.logical(1))
        assertEquals(1, zero.logical(0))
        assertEquals(null, zero.logical(2))
        assertEquals(null, zero.logical(null))
        assertTrue(AsusGlobalModeProfile.supports(AsusGlobalModeProfile.FINGERPRINT))
        assertTrue(!AsusGlobalModeProfile.supports(AsusGlobalModeProfile.FINGERPRINT.replace(".96", ".97")))
        assertTrue(normal.summary().contains("listed but inaccessible"))
    }
    @Test fun unpluggingIsNotAManualOverride() {
        fun loss(wired: Boolean = true, sameSession: Boolean = true, sinceMs: Long = 600_000, resets: Int = 0) =
            ChargingSession.loss(wired, sameSession, sinceMs, resets)
        assertEquals(BypassLoss.UNPLUGGED, loss(wired = false))
        // A quick replug happens between two checks.
        assertEquals(BypassLoss.UNPLUGGED, loss(sameSession = false))
        assertEquals(BypassLoss.EARLY_RESET, loss(sinceMs = 5_000))
        assertEquals(BypassLoss.NATIVE_CHANGE, loss(sinceMs = 5_000, resets = 1))
        assertEquals(BypassLoss.NATIVE_CHANGE, loss())
    }
    @Test fun warmBatteryKeepsBypassButColdOrUnknownReleasesIt() {
        fun reading(celsius: Float?) = BatteryReading(70, true, celsius, 0, 2)
        assertTrue(reading(47f).bypassAllowed)
        assertTrue(!reading(47f).healthy)
        for (value in listOf(-1f, 61f, null)) assertTrue(!reading(value).bypassAllowed)
        assertEquals(ChargingAction.HOLD, decide(60, true, healthy = reading(47f).bypassAllowed))
        assertEquals(ChargingAction.RELEASE, decide(60, true, healthy = reading(-1f).bypassAllowed))
        // The lower limit still wins on a warm battery.
        assertEquals(ChargingAction.RELEASE, decide(40, true, healthy = reading(47f).bypassAllowed))
    }
    @Test fun onlyMaterialDischargeEndsBypass() {
        assertTrue(!ChargingCurrentQualification.sustainedDischarge(listOf(-120, -80, -190)))
        assertTrue(!ChargingCurrentQualification.sustainedDischarge(listOf(-900, -900)))
        assertTrue(!ChargingCurrentQualification.sustainedDischarge(listOf(-900, -900, 0)))
        assertTrue(ChargingCurrentQualification.sustainedDischarge(listOf(0, -900, -400, -201)))
    }
    @Test fun recordedProfileMatchesBothNativeCaptures() {
        val normal = ChargingObservation(null, false, 1, globalMode = 0)
        assertEquals(listOf(AsusGlobalModeProfile.RECORDED_ENDPOINT),
            ChargingQualification.candidates(normal, normal.copy(globalMode = 1), normal, true))
        // Staging alone never unlocks automation.
        assertTrue(!ChargingGrant(AsusGlobalModeProfile.RECORDED_ENDPOINT, "firmware", 2000).validated)
    }
    @Test(expected = IllegalArgumentException::class)
    fun invalidRange() { ChargingRange(60, 60) }
}
