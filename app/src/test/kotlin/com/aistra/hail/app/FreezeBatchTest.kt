package com.aistra.hail.app

import org.junit.Assert.*
import org.junit.Test

class FreezeBatchTest {
    @Test fun aLargeTagUsesOneLookupPerPackageAndThreePolicyCalls() {
        val packages = (1..130).map { "example.app$it" }
        val reads = mutableListOf<String>()
        val sizes = mutableListOf<Int>()
        val result = FreezeBatch.run(packages + packages + "hail", "hail", true, {
            reads.add(it)
            AppInfo.State.UNFROZEN
        }) { sizes.add(it.size); it.toSet() }
        assertEquals(packages, reads)
        assertEquals(listOf(64, 64, 2), sizes)
        assertEquals(packages.toSet(), result.changed)
    }

    @Test fun noOpMissingSelfAndPartialFailureAreAccountedForSeparately() {
        val states = mapOf("ok" to AppInfo.State.FROZEN, "denied" to AppInfo.State.FROZEN,
            "ready" to AppInfo.State.UNFROZEN, "gone" to AppInfo.State.NOT_FOUND)
        val outcome = FreezeBatch.run(states.keys + "hail", "hail", false, states::getValue) {
            assertEquals(listOf("ok", "denied"), it)
            setOf("ok")
        }
        assertEquals(setOf("ok"), outcome.changed)
        assertEquals(setOf("ready"), outcome.unchanged)
        assertEquals(setOf("gone"), outcome.missing)
        assertEquals(setOf("denied"), outcome.failed)
        assertTrue(outcome.reachedTarget("ok"))
        assertTrue(outcome.reachedTarget("ready"))
        assertFalse(outcome.reachedTarget("denied"))
    }

    @Test fun retainedPackageIsAlreadyInactiveOnlyForFreeze() {
        for (freeze in listOf(true, false)) {
            val result = FreezeBatch.run(listOf("retained", "unknown"), "hail", freeze, {
                if (it == "retained") AppInfo.State.NOT_INSTALLED else AppInfo.State.NOT_FOUND
            }) { error("An absent package cannot be mutated") }
            assertEquals(setOf("retained"), result.notInstalled)
            assertEquals(setOf("unknown"), result.missing)
            assertEquals(freeze, result.reachedTarget("retained", freeze))
            assertFalse(result.reachedTarget("unknown", freeze))
            assertTrue(result.changed.isEmpty())
        }
    }

    @Test fun newlyFrozenCountExcludesPreviousFreezesAndNonInstalledSettings() {
        val mixed = FreezeResult(
            changed = setOf("new.one", "new.two", "repaired.old", "retained.setting"),
            unchanged = setOf("old.one", "old.two"),
            missing = setOf("missing"),
            failed = setOf("failed"),
            notInstalled = setOf("absent"),
            retainedSettings = setOf("retained.setting"),
            previouslyFrozen = setOf("repaired.old", "old.one", "old.two")
        )
        assertEquals(2, mixed.newlyFrozenCount)
        assertEquals(5, mixed.confirmedInstalledCount)
        // A successful repair must not be counted as another newly frozen app.
        assertEquals(0, mixed.copy(changed = setOf("repaired.old", "retained.setting")).newlyFrozenCount)
        assertEquals(0, mixed.copy(changed = emptySet()).newlyFrozenCount)
    }

    @Test fun mixedAndRepeatedFreezeCountOnlyTransitions() {
        val states = (1..20).associate { "app$it" to AppInfo.State.FROZEN }.toMutableMap()
        for (i in 21..23) states["app$i"] = AppInfo.State.UNFROZEN
        fun freeze() = FreezeBatch.run(states.keys + states.keys, "hail", true, states::getValue) { pending ->
            pending.forEach { states[it] = AppInfo.State.FROZEN }
            pending.toSet()
        }
        val first = freeze()
        assertEquals(3, first.newlyFrozenCount)
        assertEquals(23, first.confirmedInstalledCount)
        assertEquals(0, freeze().newlyFrozenCount)
    }

    @Test fun alreadyFrozenAndEmptySelectionsNeverTouchTheBackend() {
        for (names in listOf(emptyList(), listOf("app", "app", "hail"))) {
            val result = FreezeBatch.run(names, "hail", true, { AppInfo.State.FROZEN }) {
                error("A no-op must not reach the backend")
            }
            assertTrue(result.changed.isEmpty())
            assertTrue(result.failed.isEmpty())
        }
    }
}
