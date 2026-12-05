package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundWatchHealthTest {
    @Test fun destroyedServiceCannotStopReplacementOwner() {
        val watch = ForegroundWatchHealth()
        val oldService = Any()
        val newService = Any()
        val old = watch.begin(0, oldService)
        assertTrue(watch.connected(old, true))
        val replacement = watch.begin(100, newService)
        assertTrue(watch.connected(replacement, true))
        assertFalse(watch.stop(oldService))
        assertTrue(watch.belongsTo(newService))
        assertTrue(watch.state.active)
        assertEquals(replacement, watch.state.generation)
        assertTrue(watch.sample(replacement, 101))
        assertTrue(watch.stop(newService))
        assertFalse(watch.state.active)
    }

    @Test fun stopDuringHelperDiscoveryRejectsLateRegistration() {
        val watch = ForegroundWatchHealth()
        val service = Any()
        val pending = watch.begin(0, service)
        assertTrue(watch.stop(service))
        assertFalse(watch.belongsTo(service))
        assertFalse(watch.isCurrent(pending))
        assertFalse(watch.connected(pending, true))
        assertFalse(watch.sample(pending, 100))
    }

    @Test fun serviceIdentityCannotBeReplacedByAnEqualOwner() {
        data class Owner(val value: Int)
        val watch = ForegroundWatchHealth()
        val owner = Owner(1)
        val generation = watch.begin(0, owner)
        watch.connected(generation, true)
        assertFalse(watch.stop(Owner(1)))
        assertTrue(watch.belongsTo(owner))
        assertTrue(watch.state.active)
    }

    @Test fun lateFailureCannotStopReplacementSubscription() {
        val watch = ForegroundWatchHealth()
        val old = watch.begin(0)
        assertTrue(watch.connected(old, true))
        watch.stop()
        val replacement = watch.begin(100)
        assertTrue(watch.connected(replacement, true))
        assertFalse(watch.failed(old))
        assertFalse(watch.sample(old, 1_000))
        assertTrue(watch.state.active)
        assertEquals(-1L, watch.state.sampleAt)
    }

    @Test fun synchronousRegistrationFailureIsNotOverwrittenBySuccessfulBinderReturn() {
        val watch = ForegroundWatchHealth()
        val generation = watch.begin(0)
        assertTrue(watch.failed(generation))
        assertFalse(watch.connected(generation, true))
        assertFalse(watch.state.active)
    }

    @Test fun silentStreamsExpireEvenIfFallbackProbesStillWork() {
        val watch = ForegroundWatchHealth()
        val generation = watch.begin(100)
        watch.connected(generation, true)
        assertFalse(watch.stale(5_099))
        assertTrue(watch.stale(5_100))
        assertTrue(watch.sample(generation, 5_100))
        assertFalse(watch.stale(10_099))
        assertTrue(watch.stale(10_100))
        watch.stop()
        assertFalse(watch.stale(20_000))
        assertFalse(watch.connected(generation, true))
    }

    @Test fun firstSampleMayArriveBeforeBindReturns() {
        val watch = ForegroundWatchHealth()
        val generation = watch.begin(10)
        assertTrue(watch.sample(generation, 11))
        assertTrue(watch.connected(generation, true))
        assertTrue(watch.state.active)
        assertEquals(11L, watch.state.sampleAt)
    }
}
