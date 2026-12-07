package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundRecoverySafetyTest {
    @Test fun uncertainPriorLeaseMustBeRestoredBeforeAnotherApp() {
        assertFalse(ForegroundPolicy.mayGrantWithPending(setOf("old"), setOf("new")))
        assertFalse(ForegroundPolicy.mayGrantWithPending(setOf("new", "old"), setOf("new")))
        assertTrue(ForegroundPolicy.mayGrantWithPending(setOf("new"), setOf("new")))
        assertTrue(ForegroundPolicy.mayGrantWithPending(emptySet(), setOf("new")))
        assertFalse(ForegroundPolicy.mayGrantWithPending(emptySet(), emptySet()))
    }

    @Test fun foregroundSelectionRevisionRequiresReevaluationWithoutTaskSwitch() {
        assertFalse(ForegroundPolicy.needsPolicyReevaluation("app", "app", 10, 10))
        assertTrue(ForegroundPolicy.needsPolicyReevaluation("app", "app", 10, 11))
        assertTrue(ForegroundPolicy.needsPolicyReevaluation("app", "other", 10, 10))
    }

    @Test fun watchdogNeverWritesUnknownChainOrAfterOff() {
        assertEquals(ForegroundPolicy.ChainAction.SKIP, ForegroundPolicy.chainAction(false, false))
        assertEquals(ForegroundPolicy.ChainAction.UNVERIFIED, ForegroundPolicy.chainAction(true, null))
        assertEquals(ForegroundPolicy.ChainAction.KEEP, ForegroundPolicy.chainAction(true, true))
        assertEquals(ForegroundPolicy.ChainAction.RESTORE, ForegroundPolicy.chainAction(true, false))
    }
}
