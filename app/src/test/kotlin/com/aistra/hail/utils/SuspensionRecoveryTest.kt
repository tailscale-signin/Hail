package com.aistra.hail.utils

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class SuspensionRecoveryTest {
    @Test fun allBulkRefusalsRecoverThroughBoundedSingletonWrites() {
        val names = (1..64).map { "app.$it" }
        val state = mutableSetOf<String>()
        val calls = mutableListOf<List<String>>()
        val result = SuspensionRecovery.run(names, true, names.associateWith { SuspensionCapability.ALLOWED },
            write = { batch ->
                calls += batch.toList()
                if (batch.size > 1) batch.toSet() else { state += batch; emptySet() }
            }, observe = { if (it in state) SuspensionObservation.SUSPENDED else SuspensionObservation.UNSUSPENDED })
        assertEquals(names.toSet(), result.verified)
        assertEquals(65, calls.size)
        assertEquals(names.toSet(), result.retried)
        assertTrue(result.failures.isEmpty())
    }

    @Test fun partialAcceptanceRetriesOnlyExplicitlyRefusedUnsuspendedTargets() {
        val calls = mutableListOf<List<String>>()
        val state = mutableSetOf("raced")
        val names = listOf("accepted", "refused", "raced")
        val result = SuspensionRecovery.run(names, true, names.associateWith { SuspensionCapability.ALLOWED },
            write = { batch ->
                calls += batch.toList()
                if (batch.size > 1) { state += "accepted"; setOf("refused", "raced") }
                else { state += batch; emptySet() }
            }, observe = { if (it in state) SuspensionObservation.SUSPENDED else SuspensionObservation.UNSUSPENDED })
        assertEquals(names.toSet(), result.verified)
        assertEquals(listOf(names, listOf("refused")), calls)
    }

    @Test fun persistentExplicitRefusalCanUseOnlyTheOriginallyRequestedDisable() {
        val names = listOf("one", "two")
        val result = SuspensionRecovery.run(names, true, names.associateWith { SuspensionCapability.ALLOWED },
            write = { it.toSet() }, observe = { SuspensionObservation.UNSUSPENDED })
        assertTrue(result.verified.isEmpty())
        assertEquals(names.toSet(), result.retried)
        assertTrue(result.failures.values.all { it.mayUseRequestedDisable })
    }

    @Test fun protectedAndUserRestrictedPackagesAreNeverWrittenOrRecoveredByDisable() {
        val names = listOf("protected", "restricted")
        val result = SuspensionRecovery.run(names, true, mapOf(
            "protected" to SuspensionCapability.PROTECTED, "restricted" to SuspensionCapability.USER_RESTRICTED),
            write = { error("Protected targets must not reach the backend") },
            observe = { SuspensionObservation.UNSUSPENDED })
        assertTrue(result.verified.isEmpty())
        assertTrue(result.retried.isEmpty())
        assertTrue(result.failures.values.none { it.mayUseRequestedDisable })
    }

    @Test fun uncertainRepliesAreObservedWithoutReplayEvenIfSomeChangesLanded() {
        var calls = 0
        val names = listOf("changed", "unknown")
        val result = SuspensionRecovery.run(names, true, names.associateWith { SuspensionCapability.ALLOWED },
            write = { calls++; throw IllegalStateException("Binder reply lost") },
            observe = { if (it == "changed") SuspensionObservation.SUSPENDED else SuspensionObservation.UNKNOWN })
        assertEquals(1, calls)
        assertEquals(setOf("changed"), result.verified)
        assertFalse(result.failures.getValue("unknown").mayUseRequestedDisable)
        assertTrue(result.retried.isEmpty())
    }

    @Test fun absentUnknownCapabilityAndUnreadableTargetsNeverAuthorizeDisable() {
        val names = listOf("absent", "unknown", "unreadable")
        val result = SuspensionRecovery.run(names, true, mapOf(
            "absent" to SuspensionCapability.ALLOWED, "unreadable" to SuspensionCapability.ALLOWED),
            write = { it.toSet() }, observe = {
                when (it) {
                    "absent" -> SuspensionObservation.NOT_INSTALLED
                    "unreadable" -> SuspensionObservation.UNKNOWN
                    else -> SuspensionObservation.UNSUSPENDED
                }
            })
        assertTrue(result.verified.isEmpty())
        assertTrue(result.retried.isEmpty())
        assertTrue(result.failures.values.none { it.mayUseRequestedDisable })
    }

    @Test fun acceptedButUnverifiedWritesCannotSwitchFreezeMethod() {
        val result = SuspensionRecovery.run(listOf("app"), true, mapOf("app" to SuspensionCapability.ALLOWED),
            write = { emptySet() }, observe = { SuspensionObservation.UNSUSPENDED })
        assertEquals("READBACK_MISMATCH", result.failures.getValue("app").category)
        assertFalse(result.failures.getValue("app").mayUseRequestedDisable)
    }

    @Test fun releasingSuspensionStillWorksWhenPolicyDisallowsAddingOne() {
        val result = SuspensionRecovery.run(listOf("app"), false, mapOf("app" to SuspensionCapability.USER_RESTRICTED),
            write = { emptySet() }, observe = { SuspensionObservation.UNSUSPENDED })
        assertEquals(setOf("app"), result.verified)
    }

    @Test fun cancellationNeverBecomesAFailedOrSuccessfulFreeze() {
        try {
            SuspensionRecovery.run(listOf("app"), true, emptyMap(),
                write = { throw CancellationException("cancelled") }, observe = { SuspensionObservation.SUSPENDED })
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }
}
