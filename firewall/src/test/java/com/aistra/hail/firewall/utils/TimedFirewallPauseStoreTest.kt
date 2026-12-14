package com.aistra.hail.firewall.utils

import com.aistra.hail.firewall.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test

class TimedFirewallPauseStoreTest {
    private fun record(key: String = "com.example.app") = TimedFirewallPausePolicy.Record(key, 10042,
        "a".repeat(64), "b".repeat(64), 100, 60_100, 7)

    @Test fun leaseAndSelectionChangeCommitTogetherBeforeAnyRuleWrite() {
        val prefs = ManualFirewallStateTest.MemoryPreferences()
        prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("com.example.app", "com.example.other"))
            .putInt(MainActivity.KEY_SELECTED_COUNT, 2).commit()
        TimedFirewallPauses.save(prefs, mapOf("com.example.app" to record()), setOf("com.example.other"))
        assertEquals(setOf("com.example.other"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, mutableSetOf<String>()))
        assertEquals(1, prefs.getInt(MainActivity.KEY_SELECTED_COUNT, -1))
        assertEquals(record(), TimedFirewallPauses.records(prefs)["com.example.app"])
        assertTrue(prefs.committed.last().containsKey(TimedFirewallPauses.KEY_LEASES))
    }

    @Test fun failedDiskCommitRollsBackTheInMemorySelectionAndLease() {
        val prefs = ManualFirewallStateTest.MemoryPreferences()
        prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("com.example.app"))
            .putInt(MainActivity.KEY_SELECTED_COUNT, 1).commit()
        prefs.failNextCommits = 1
        assertTrue(runCatching { TimedFirewallPauses.save(prefs, mapOf("com.example.app" to record()), emptySet()) }.isFailure)
        assertEquals(setOf("com.example.app"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, mutableSetOf<String>()))
        assertEquals(1, prefs.getInt(MainActivity.KEY_SELECTED_COUNT, -1))
        assertTrue(TimedFirewallPauses.records(prefs).isEmpty())
    }

    @Test fun restoringOneLeasePreservesAnotherOwnersPause() {
        val prefs = ManualFirewallStateTest.MemoryPreferences()
        val first = record()
        val second = record("com.example.other").copy(uid = 10043)
        TimedFirewallPauses.save(prefs, mapOf(first.key to first, second.key to second))
        TimedFirewallPauses.remove(prefs, first.key)
        assertEquals(mapOf(second.key to second), TimedFirewallPauses.records(prefs))
    }

    @Test fun malformedLedgerCannotBeReadAsAnEmptySuccessfulRecovery() {
        val prefs = ManualFirewallStateTest.MemoryPreferences()
        prefs.edit().putString(TimedFirewallPauses.KEY_LEASES, "broken").commit()
        assertTrue(runCatching { TimedFirewallPauses.records(prefs) }.isFailure)
        assertEquals("broken", prefs.getString(TimedFirewallPauses.KEY_LEASES, null))
    }

    @Test fun lateBackendCompletionCannotRestoreACancelledLease() {
        val prefs = ManualFirewallStateTest.MemoryPreferences()
        val original = record()
        TimedFirewallPauses.save(prefs, mapOf(original.key to original))
        TimedFirewallPauses.remove(prefs, original.key)
        assertFalse(TimedFirewallPauses.update(prefs, original.copy(phase = TimedFirewallPausePolicy.Phase.RESTORING)))
        assertTrue(TimedFirewallPauses.records(prefs).isEmpty())
    }
}
