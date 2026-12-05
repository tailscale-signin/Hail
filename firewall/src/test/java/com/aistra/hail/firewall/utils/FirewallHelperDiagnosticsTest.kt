package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FirewallHelperDiagnosticsTest {
    private val capabilities = "OK HAIL-FIREWALL-CAPABILITIES 1 sdk=35 uidReadMethod=1 uidWriteMethod=1 chainReadMethod=1 chainWriteMethod=1 meteredWriteMethod=0 boundedReadback=1 helperVersion=4710 secret=TOPSECRET"
    private fun metrics(instance: Long = 11, reads: Int = 10, retries: Int = 1) =
        "OK HAIL-FIREWALL-METRICS 1 instance=$instance reads=$reads snapshots=4 writes=2 retries=$retries verified=2 unverified=0 elapsedMs=5"

    @Test fun parsesOnlyAllowlistedFramedFieldsAndHelperWideDeltas() {
        val diagnostics = FirewallHelperDiagnostics.from(capabilities to metrics(), capabilities to metrics(reads = 15, retries = 3))
        assertTrue(diagnostics.available)
        assertEquals(35, diagnostics.sdk)
        assertEquals(4710, diagnostics.version)
        assertEquals(5L, diagnostics.interval["reads"])
        assertEquals(2L, diagnostics.interval["retries"])
        val output = StringBuilder().also(diagnostics::appendTo).toString()
        assertTrue(output.contains("Helper-wide interval"))
        assertFalse(output.contains("TOPSECRET"))
        assertFalse(output.contains("instance"))
    }

    @Test fun helperRestartOrDecreasingCountersHasUnknownDeltas() {
        assertTrue(FirewallHelperDiagnostics.from(capabilities to metrics(), capabilities to metrics(instance = 12, reads = 30)).interval.isEmpty())
        assertTrue(FirewallHelperDiagnostics.from(capabilities to metrics(), capabilities to metrics(reads = 9)).interval.isEmpty())
        assertTrue(FirewallHelperDiagnostics.from(capabilities to metrics().replace("instance=11 ", ""), capabilities to metrics()).interval.isEmpty())
    }

    @Test fun retainedHelperHasSafeIdentityWithoutInventedCapabilities() {
        val unknown = "UNKNOWN helperVersion=4709 retainedForRecovery=1 private.path TOPSECRET"
        val diagnostics = FirewallHelperDiagnostics.from(unknown to "UNKNOWN", unknown to "UNKNOWN")
        assertFalse(diagnostics.available)
        assertEquals(4709, diagnostics.version)
        assertTrue(diagnostics.retainedForRecovery)
        assertTrue(diagnostics.methods.isEmpty())
        assertFalse(StringBuilder().also(diagnostics::appendTo).toString().contains("TOPSECRET"))
    }

    @Test fun failureDetailsIncludeOnlyTypedStagesRulesAndSmallNumericFields() {
        val details = FirewallVerificationDetails.sanitized(listOf(
            "secret=TOPSECRET uid=12345 stage=VERIFY expected=2 observed=0 attempts=4 elapsedMs=250 [UID_BATCH_READBACK]",
            "stage=PRIVATE_SECRET expected=12345 observed=SECRET attempts=600 elapsedMs=999999999999"))
        assertEquals(listOf("stage=VERIFY expected=2 observed=0 attempts=4 elapsedMs=250"), details)
        assertFalse(details.toString().contains("12345"))
        assertFalse(details.toString().contains("TOPSECRET"))
    }

    @Test fun duplicateAndMalformedFramesDoNotCreateCapabilities() {
        assertFalse(FirewallHelperDiagnostics.from("junk $capabilities" to "UNKNOWN", "UNKNOWN" to "UNKNOWN").available)
        assertFalse(FirewallHelperDiagnostics.from("$capabilities sdk=34" to "UNKNOWN", "UNKNOWN" to "UNKNOWN").available)
    }
}
