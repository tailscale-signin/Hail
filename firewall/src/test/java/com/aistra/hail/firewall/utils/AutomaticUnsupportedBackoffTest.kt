package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class AutomaticUnsupportedBackoffTest {
    @Test fun verifiedSystemIdentityWaitsForRelevantChangeInsteadOfPeriodicProbe() {
        val cache = AutomaticUnsupportedBackoff(intervalMs = 100)
        val identity = mapOf("app" to "user0|uid1001|boot9|shizuku|firmware1|policy1")
        cache.record(setOf("app"), setOf("app"), 1, identity)
        assertEquals(setOf("app"), cache.deferred(setOf("app"), emptySet(), 50_000, identity))
        assertTrue(cache.deferred(setOf("app"), setOf("app"), 50_001, identity).isEmpty())
        assertTrue(cache.deferred(setOf("app"), emptySet(), 50_002, mapOf("app" to "replacement-uid")).isEmpty())
    }

    @Test fun missingIdentityCannotKeepPermanentExclusionAlive() {
        val cache = AutomaticUnsupportedBackoff()
        cache.record(setOf("a"), setOf("a"), 10, mapOf("a" to "known"))
        assertTrue(cache.deferred(setOf("a"), emptySet(), 11).isEmpty())
    }

    @Test fun unsupportedIsDeferredWithoutSuppressingExplicitOrUnrelatedWork() {
        val cache = AutomaticUnsupportedBackoff(intervalMs = 100)
        cache.record(setOf("a", "b"), setOf("a"), 1)
        assertEquals(setOf("a"), cache.deferred(setOf("a", "b", "c"), emptySet(), 2))
        assertTrue(cache.deferred(setOf("a"), setOf("a"), 3).isEmpty())
        assertTrue(cache.deferred(setOf("a"), emptySet(), 101).isEmpty())
    }

    @Test fun successfulOrDifferentOutcomeClearsOnlyTheExaminedRefusal() {
        val cache = AutomaticUnsupportedBackoff()
        cache.record(setOf("a", "b"), setOf("a", "b"), 10)
        cache.record(setOf("a"), emptySet(), 11)
        assertEquals(setOf("b"), cache.deferred(setOf("a", "b"), emptySet(), 12))
    }

    @Test fun packageAndBackendEventsReopenOnlyAppropriateEligibility() {
        val cache = AutomaticUnsupportedBackoff()
        cache.record(setOf("0:com.a", "10:com.a", "com.b"), setOf("0:com.a", "10:com.a", "com.b"), 100)
        cache.invalidate { it.endsWith(":com.a") }
        assertEquals(setOf("com.b"), cache.deferred(setOf("0:com.a", "10:com.a", "com.b"), emptySet(), 101))
        cache.clear()
        assertTrue(cache.deferred(setOf("com.b"), emptySet(), 102).isEmpty())
    }

    @Test fun cacheIsBoundedAndMonotonicClockResetDoesNotSuppressWork() {
        val cache = AutomaticUnsupportedBackoff(capacity = 1)
        cache.record(setOf("a"), setOf("a"), 100)
        cache.record(setOf("b"), setOf("b"), 101)
        assertEquals(setOf("b"), cache.deferred(setOf("a", "b"), emptySet(), 102))
        assertTrue(cache.deferred(setOf("b"), emptySet(), 1).isEmpty())
    }
}
