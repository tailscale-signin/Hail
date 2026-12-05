package com.aistra.hail.ui

import com.aistra.hail.app.FreezeResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** Quiet actions still retain precise outcome counts for decision logs. */
class FreezeResultCountsTest {
    @Test fun thawCountsExcludeRetainedSettingsAndUnchangedApps() {
        val result = FreezeResult(changed = setOf("new.one", "new.two", "retained"),
            unchanged = setOf("already.enabled"), missing = setOf("not.found"),
            failed = setOf("denied"), notInstalled = setOf("absent"), retainedSettings = setOf("retained"))
        assertEquals(2, result.newlyUnfrozenCount)
        assertEquals(1, result.copy(changed = setOf("new.one", "retained")).newlyUnfrozenCount)
        assertEquals(0, result.copy(changed = emptySet()).newlyUnfrozenCount)
    }

    @Test fun freezeCountsExcludeRepairsAndRepeatedChanges() {
        val partial = FreezeResult(changed = setOf("new", "repaired", "retained.changed"),
            unchanged = setOf("already.frozen", "retained.unchanged"), missing = setOf("unknown"),
            failed = setOf("denied"), notInstalled = setOf("absent"),
            retainedSettings = setOf("retained.changed", "retained.unchanged"),
            previouslyFrozen = setOf("already.frozen", "repaired"))
        val repeated = partial.copy(changed = emptySet(), unchanged = partial.changed + partial.unchanged)
        assertEquals(3, partial.confirmedInstalledCount)
        assertEquals(3, repeated.confirmedInstalledCount)
        assertEquals(1, partial.newlyFrozenCount)
        assertEquals(0, repeated.newlyFrozenCount)
        assertEquals(2, partial.copy(changed = partial.changed + "another.new").newlyFrozenCount)
    }
}
