package com.aistra.hail.app

import org.junit.Assert.*
import org.junit.Test

class FreezeUndoStateTest {
    private val entry = FreezeUndoState.Entry("one.app", "shizuku_disable", FreezeUndoState.Identity(10001, 1, 2))
    @Test fun newerRequestCannotBeOverwrittenByLateOldCompletion() {
        val state = FreezeUndoState()
        val old = state.newRequest()
        state.newRequest()
        state.remember(old, 10, 1, "policy", listOf(entry))
        assertNull(state.peek(11, 1))
    }
    @Test fun undoIsSingleUseAndRejectsEpochPolicyRevisionAndClockChanges() {
        val state = FreezeUndoState(100)
        state.remember(state.newRequest(), 10, 1, "policy", listOf(entry))
        val receipt = state.take(11, 1)!!
        assertNull(state.take(11, 1))
        assertTrue(state.compatible(receipt, 11, 1, "policy"))
        assertFalse(state.compatible(receipt, 9, 1, "policy"))
        assertFalse(state.compatible(receipt, 110, 1, "policy"))
        assertFalse(state.compatible(receipt, 11, 2, "policy"))
        assertFalse(state.compatible(receipt, 11, 1, "new-policy"))
        state.newRequest()
        assertFalse(state.compatible(receipt, 11, 1, "policy"))
    }
    @Test fun replacementPackageInvalidatesOnlyAnAffectedReceipt() {
        val state = FreezeUndoState()
        state.remember(state.newRequest(), 10, 1, "p", listOf(entry))
        state.invalidate(setOf("other.app"))
        assertNotNull(state.peek(11, 1))
        state.invalidate(setOf(entry.packageName))
        assertNull(state.peek(11, 1))
    }
}
