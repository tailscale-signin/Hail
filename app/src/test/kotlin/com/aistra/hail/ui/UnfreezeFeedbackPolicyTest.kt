package com.aistra.hail.ui

import com.aistra.hail.app.FreezeResult
import com.aistra.hail.app.HailApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnfreezeFeedbackPolicyTest {
    @Test fun singleAndZeroThawsAreAlwaysSilent() {
        for (count in listOf(-1, 0, 1)) {
            for (origin in listOf(null, "home", "api", HailApi.TILE, HailApi.WIDGET, HailApi.SHORTCUT)) {
                assertFalse(UnfreezeFeedbackPolicy.shouldShow(count, origin))
            }
        }
    }

    @Test fun widgetAndLauncherActionsAreSilentEvenForBulkThaws() {
        for (count in listOf(2, 3, 200)) {
            assertFalse(UnfreezeFeedbackPolicy.shouldShow(count, HailApi.WIDGET))
            assertFalse(UnfreezeFeedbackPolicy.shouldShow(count, HailApi.SHORTCUT))
            assertTrue(UnfreezeFeedbackPolicy.shouldShow(count, null))
            assertTrue(UnfreezeFeedbackPolicy.shouldShow(count, "home"))
            assertTrue(UnfreezeFeedbackPolicy.shouldShow(count, "api"))
        }
    }

    @Test fun countOnlyChangedInstalledPackagesNotRetainedSettings() {
        val result = FreezeResult(
            changed = setOf("new.one", "new.two", "retained"),
            unchanged = setOf("already.enabled"),
            missing = setOf("not.found"),
            failed = setOf("denied"),
            notInstalled = setOf("absent"),
            retainedSettings = setOf("retained")
        )
        assertEquals(2, result.newlyUnfrozenCount)
        assertEquals(1, result.copy(changed = setOf("new.one", "retained")).newlyUnfrozenCount)
        assertEquals(0, result.copy(changed = emptySet()).newlyUnfrozenCount)
    }
}
