package com.aistra.hail.rog.power

import org.junit.Assert.*
import org.junit.Test

class BatterySelectionTest {
    private val one = ManagedApp("example.one", 10234, 42L, true)
    private val two = ManagedApp("example.two", 10235, 43L, true)

    @Test fun mixedSelectionSkipsIneligiblePackagesAndPreservesPausedExternalRestrictions() {
        val paused = one.copy(exemptUntil = 123456789, owned = false)
        val edit = BatterySelection.edit(listOf(paused), listOf(one.pkg, two.pkg, two.pkg, "android"), true) {
            when (it) { one.pkg -> one; two.pkg -> two; else -> null }
        }
        assertEquals(listOf(paused, two), edit.apps)
        assertEquals(SelectionResult(1, 1, 1), edit.result)
    }

    @Test fun removalDoesNotRequireLookupOrDiscardRestorationIdentity() {
        val edit = BatterySelection.edit(listOf(one, two), listOf(one.pkg, "other.app"), false) { error("lookup") }
        assertEquals(listOf(one.copy(enabled = false), two), edit.apps)
        assertEquals(SelectionResult(1, 1, 0), edit.result)
    }

    @Test fun reselectAfterReinstallDoesNotInheritPriorPauseOrOwnership() {
        val old = one.copy(installed = 3, exemptUntil = 3456, owned = false)
        val edit = BatterySelection.edit(listOf(old), listOf(one.pkg), true) { one }
        assertEquals(listOf(one), edit.apps)
        assertFalse(old.sameInstall(one))
        assertFalse(one.sameInstall(one.copy(uid = 11234)))
        assertEquals(SelectionResult(1, 0, 0), edit.result)
    }

    @Test fun singleAndBulkEditsUseTheSameSemantics() {
        val available = listOf(one, two).associateBy { it.pkg }
        val bulk = BatterySelection.edit(emptyList(), available.keys, true, available::get)
        val singles = available.keys.fold(emptyList<ManagedApp>()) { saved, pkg ->
            BatterySelection.edit(saved, listOf(pkg), true, available::get).apps
        }
        assertEquals(bulk.apps, singles)
        assertEquals(SelectionResult(2, 0, 0), bulk.result)
        val repeat = BatterySelection.edit(singles, available.keys, true, available::get)
        assertEquals(SelectionResult(0, 2, 0), repeat.result)
    }
}
