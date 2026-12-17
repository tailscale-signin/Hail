package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test

class ConfirmedAbsenceCacheTest {
    private val key = ConfirmedAbsenceCache.Key("one.app", 0, "shizuku_disable", 1)
    @Test fun identityEpochUserAndExpiryNeverShareNegativeEvidence() {
        val cache = ConfirmedAbsenceCache(ttlMs = 100)
        cache.remember(key, 10)
        assertTrue(cache.contains(key, 109))
        assertFalse(cache.contains(key.copy(user = 10), 20))
        assertFalse(cache.contains(key.copy(backendEpoch = 2), 20))
        assertFalse(cache.contains(key.copy(mode = "su_disable"), 20))
        assertFalse(cache.contains(key, 110))
        cache.remember(key, 10)
        assertFalse(cache.contains(key, 9))
    }
    @Test fun packageEventsAndBoundedEvictionInvalidateEntries() {
        val cache = ConfirmedAbsenceCache(capacity = 2)
        cache.remember(key, 0)
        cache.remember(key.copy(packageName = "two.app"), 0)
        cache.remember(key.copy(packageName = "three.app"), 0)
        assertFalse(cache.contains(key, 1))
        cache.invalidate(listOf("two.app"))
        assertFalse(cache.contains(key.copy(packageName = "two.app"), 1))
        assertTrue(cache.contains(key.copy(packageName = "three.app"), 1))
        cache.invalidate()
        assertFalse(cache.contains(key.copy(packageName = "three.app"), 1))
    }
}
