package com.aistra.hail.app

import org.junit.Assert.*
import org.junit.Test

class DiagnosticRecoveryPolicyTest {
    @Test fun explicitAndroidRefusalIsScopedAndExpires() {
        val cache = AutomaticFreezeRestrictions()
        cache.record("keyboard", "shell", SecurityException("Shell cannot change component state for null to 3"), 100)
        assertNotNull(cache.reason("keyboard", "shell", 101))
        assertNull(cache.reason("keyboard", "root", 101))
        assertNull(cache.reason("other", "shell", 101))
        assertNull(cache.reason("keyboard", "shell", 100 + AutomaticFreezeRestrictions.MAX_AGE_MS))
    }

    @Test fun oemRestrictionDoesNotPoisonReinstallationOrBackendChange() {
        val cache = AutomaticFreezeRestrictions()
        cache.record("oem", "shell", IllegalArgumentException("oem can't be disabled!"), 100)
        assertNotNull(cache.reason("oem", "shell", 101))
        cache.invalidate("oem")
        assertNull(cache.reason("oem", "shell", 102))
        cache.record("oem", "shell", IllegalArgumentException("oem can't be disabled!"), 103)
        cache.clear()
        assertNull(cache.reason("oem", "shell", 104))
    }

    @Test fun transientFailuresAreNeverSuppressed() {
        val cache = AutomaticFreezeRestrictions()
        cache.record("app", "shell", SecurityException("Binder permission not available"), 0)
        cache.record("app", "shell", IllegalArgumentException("Unknown package"), 0)
        assertNull(cache.reason("app", "shell", 1))
    }

    @Test fun homeResumeReconciliationIsBounded() {
        val gate = ResumeFirewallRecheck()
        assertTrue(gate.admit(0))
        assertFalse(gate.admit(1))
        assertFalse(gate.admit(29_999))
        assertTrue(gate.admit(30_000))
        assertTrue(gate.admit(0))
    }
}
