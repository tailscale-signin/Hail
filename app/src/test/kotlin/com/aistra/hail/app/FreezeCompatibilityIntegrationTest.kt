package com.aistra.hail.app

import com.aistra.hail.utils.SuspensionCapability
import com.aistra.hail.utils.SuspensionObservation
import com.aistra.hail.utils.SuspensionRecovery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Exercise AppManager's real batch, refusal/retry and original-mode recovery components together. */
class FreezeCompatibilityIntegrationTest {
    @Test fun totalSuspensionRefusalRecovers170InstalledAppsWithoutClaimingProtectedOrAbsentTargets() = runBlocking {
        val names = (1..170).map { "app.$it" }
        val candidates = linkedSetOf<String>()
        val suspensionCalls = mutableListOf<List<String>>()
        val disableCalls = mutableListOf<String>()
        val states = (names + "protected" + "absent").associateWith {
            if (it == "absent") AppInfo.State.NOT_INSTALLED else AppInfo.State.UNFROZEN
        }.toMutableMap()
        val primary = FreezeBatch.run(states.keys, "hail", true, states::getValue) { batch ->
            val response = SuspensionRecovery.run(batch, true,
                batch.associateWith { if (it == "protected") SuspensionCapability.PROTECTED else SuspensionCapability.ALLOWED },
                write = { suspensionCalls += it.toList(); it.toSet() },
                observe = { SuspensionObservation.UNSUSPENDED })
            response.failures.filterValues { it.mayUseRequestedDisable }.keys.forEach(candidates::add)
            response.verified
        }
        val result = FreezeCompatibilityRecovery.recover(primary, candidates,
            originalDisable = true, freezing = true, rebootSafeRoute = true, ownsPrivacyJournal = false) { retry ->
            FreezeBatch.run(retry, "hail", true, states::getValue) { batch ->
                disableCalls += batch
                batch.forEach { states[it] = AppInfo.State.FROZEN }
                batch.toSet()
            }.copy(recoveryFallbacks = retry)
        }
        assertEquals(names.toSet(), disableCalls.toSet())
        assertEquals(170, disableCalls.size)
        assertFalse(suspensionCalls.flatten().contains("protected"))
        assertFalse(suspensionCalls.flatten().contains("absent"))
        assertEquals(names.toSet(), result.changed)
        assertEquals(setOf("protected"), result.failed)
        assertEquals(setOf("absent"), result.notInstalled)
        assertEquals(170, result.newlyFrozenCount)
        assertEquals(names.toSet(), result.recoveryFallbacks)
        assertTrue(result.changed.intersect(result.failed).isEmpty())
    }

    @Test fun partialSuspensionSuccessAndAnUncertainReplyNeverReplayAcceptedOrUnknownMutations() = runBlocking {
        val names = listOf("suspend.ok", "retry.ok", "unknown")
        val candidates = mutableSetOf<String>()
        val initial = FreezeBatch.run(names, "hail", true, { AppInfo.State.UNFROZEN }) { batch ->
            val result = SuspensionRecovery.run(batch, true,
                batch.associateWith { SuspensionCapability.ALLOWED },
                write = { it.filterNot { pkg -> pkg == "suspend.ok" }.toSet() },
                observe = { when (it) {
                    "suspend.ok" -> SuspensionObservation.SUSPENDED
                    "unknown" -> SuspensionObservation.UNKNOWN
                    else -> SuspensionObservation.UNSUSPENDED
                } })
            result.failures.filterValues { it.mayUseRequestedDisable }.keys.forEach(candidates::add)
            result.verified
        }
        val recovered = FreezeCompatibilityRecovery.recover(initial, candidates, true, true, true, false) { retry ->
            assertEquals(setOf("retry.ok"), retry)
            FreezeResult(retry, emptySet(), emptySet(), emptySet(), recoveryFallbacks = retry)
        }
        assertEquals(setOf("suspend.ok", "retry.ok"), recovered.changed)
        assertEquals(setOf("unknown"), recovered.failed)
        assertEquals(setOf("retry.ok"), recovered.recoveryFallbacks)
    }

    @Test fun anExplicitSuspensionRequestNeverInvokesTheDisableBackend() = runBlocking {
        val primary = FreezeResult(emptySet(), emptySet(), emptySet(), setOf("app"))
        val result = FreezeCompatibilityRecovery.recover(primary, setOf("app"),
            originalDisable = false, freezing = true, rebootSafeRoute = true, ownsPrivacyJournal = false) {
            error("Changing the explicitly selected suspension method is not permitted")
        }
        assertEquals(primary, result)
    }
}
