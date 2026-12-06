package com.aistra.hail.firewall.utils

import android.content.SharedPreferences
import com.aistra.hail.firewall.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test

class FreezeFirewallBootStateTest {
    private val boot = "freeze_firewall_verified_boot"
    private val owners = "freeze_firewall_owners"
    private val pending = "freeze_firewall_pending"
    private val releases = "freeze_firewall_pending_releases_v2"
    private val verified = "freeze_firewall_verified_keys"
    private val automaticReleases = "freeze_firewall_automatic_releases"

    @Test fun automaticPreferenceDefaultsOnAndOffCommitsCleanupWithoutTouchingManualIntent() {
        val prefs = MemoryPreferences(mapOf(
            owners to setOf("automatic"), pending to setOf("not.applied"),
            verified to setOf("automatic", "alias"),
            MainActivity.KEY_ACTIVE_PACKAGES to setOf("automatic", "alias", "manual"),
            MainActivity.KEY_SELECTED_APPS to setOf("manual"),
            ManualFirewallState.KEY_INTENT to true
        ))
        assertTrue(FreezeFirewall.automaticEnabled(prefs))
        assertTrue(FreezeFirewall.requestAutomaticState(prefs, false))
        val transaction = prefs.committed.single()
        assertEquals(false, transaction[FreezeFirewall.KEY_AUTOMATIC_ENABLED])
        assertEquals(setOf("automatic"), transaction[owners])
        assertEquals(setOf("automatic"), transaction[automaticReleases])
        assertEquals(emptySet<String>(), transaction[pending])
        assertEquals(emptySet<String>(), transaction[verified])
        assertEquals(setOf("manual"), transaction[MainActivity.KEY_ACTIVE_PACKAGES])
        assertEquals(setOf("manual"), transaction[MainActivity.KEY_SELECTED_APPS])
        assertEquals(true, transaction[ManualFirewallState.KEY_INTENT])
        val reopened = MemoryPreferences(transaction)
        assertFalse(FreezeFirewall.automaticEnabled(reopened))
        assertEquals(setOf("automatic"), reopened.getStringSet(automaticReleases, null))
    }

    @Test fun reenableKeepsEarlierCleanupButDoesNotCreateRulesOrAcquisitionDebt() {
        val prefs = MemoryPreferences(mapOf(owners to setOf("automatic"), pending to setOf("not.applied")))
        assertTrue(FreezeFirewall.requestAutomaticState(prefs, false))
        assertTrue(FreezeFirewall.requestAutomaticState(prefs, true))
        assertTrue(FreezeFirewall.automaticEnabled(prefs))
        assertEquals(setOf("automatic"), prefs.getStringSet(automaticReleases, null))
        assertEquals(emptySet<String>(), prefs.getStringSet(pending, null))
        assertEquals(2L, prefs.getLong("freeze_firewall_automatic_revision", -1))
    }

    @Test fun failedAutomaticPreferenceCommitLeavesThePreviousRequestAndOwnershipIntact() {
        val original = mapOf(owners to setOf("automatic"), pending to setOf("pending"))
        val prefs = MemoryPreferences(original)
        prefs.failNextCommit = true
        assertFalse(FreezeFirewall.requestAutomaticState(prefs, false))
        assertTrue(FreezeFirewall.automaticEnabled(prefs))
        assertEquals(original, prefs.all)
    }

    @Test fun failedDiskWriteRestoresAndroidPreferencesMemoryBeforeReturningRejected() {
        for (previous in listOf(null, true, false)) {
            val original = mutableMapOf<String, Any?>(owners to setOf("automatic"),
                pending to setOf("pending"), verified to setOf("automatic", "alias"),
                "freeze_firewall_automatic_revision" to 4L,
                MainActivity.KEY_ACTIVE_PACKAGES to setOf("automatic", "alias", "manual"),
                ManualFirewallState.KEY_INTENT to true)
            previous?.let { original[FreezeFirewall.KEY_AUTOMATIC_ENABLED] = it }
            val prefs = MemoryPreferences(original)
            prefs.failAfterMemoryWrite = true
            assertFalse(FreezeFirewall.requestAutomaticState(prefs, !(previous ?: true)))
            assertEquals(previous ?: true, FreezeFirewall.automaticEnabled(prefs))
            assertEquals(original, prefs.all)
            assertEquals("Only the previous accepted state reaches disk", original, prefs.committed.single())
        }
    }

    @Test fun rebootAndImportedOffPreferencePreserveOnlyCleanupDebt() {
        val prefs = MemoryPreferences(mapOf(FreezeFirewall.KEY_AUTOMATIC_ENABLED to false,
            boot to 20, owners to setOf("automatic"), pending to setOf("old.acquisition"),
            verified to setOf("automatic")))
        assertTrue(FreezeFirewall.prepareBoot(prefs, 21))
        assertEquals(setOf("automatic"), prefs.getStringSet(owners, null))
        assertEquals(setOf("automatic"), prefs.getStringSet(automaticReleases, null))
        assertEquals(emptySet<String>(), prefs.getStringSet(pending, null))
        assertEquals(emptySet<String>(), prefs.getStringSet(verified, null))
        assertFalse(FreezeFirewall.automaticEnabled(MemoryPreferences(prefs.all)))
    }

    @Test fun rebootDebtAndBootInvalidationCommitTogetherBeforeLaterOperations() {
        val prefs = MemoryPreferences(mapOf(
            boot to 20, owners to setOf("frozen", "unknown", "release"),
            pending to setOf("earlier.pending", "release"), releases to setOf("release"),
            verified to setOf("frozen", "alias", "release"),
            MainActivity.KEY_ACTIVE_PACKAGES to setOf("frozen", "alias", "release", "manual")
        ))
        assertTrue(FreezeFirewall.prepareBoot(prefs, 21))
        val transaction = prefs.committed.single()
        assertEquals(21, transaction[boot])
        assertEquals(setOf("earlier.pending", "frozen", "unknown"), transaction[pending])
        assertEquals(emptySet<String>(), transaction[verified])
        assertEquals(setOf("manual"), transaction[MainActivity.KEY_ACTIVE_PACKAGES])
        assertEquals(setOf("frozen", "unknown", "release"), transaction[owners])
        assertEquals(setOf("release"), transaction[releases])

        // Restarting after that transaction must preserve the recorded debt.
        val reopened = MemoryPreferences(transaction)
        assertTrue(FreezeFirewall.prepareBoot(reopened, 21))
        assertTrue(reopened.committed.isEmpty())
        assertEquals(setOf("earlier.pending", "frozen", "unknown"), reopened.getStringSet(pending, null))
    }

    @Test fun sameBootInvalidationCannotRecreateCompletedAcquisitionDebt() {
        val prefs = MemoryPreferences(mapOf(boot to 21, owners to setOf("completed"),
            pending to emptySet<String>(), verified to emptySet<String>()))
        assertTrue(FreezeFirewall.prepareBoot(prefs, 21))
        assertTrue(prefs.committed.isEmpty())
        assertEquals(emptySet<String>(), prefs.getStringSet(pending, null))
    }

    @Test fun unknownBootCannotAuthorizeReplacementOfExistingOwners() {
        val prefs = MemoryPreferences(mapOf(owners to setOf("legacy.owner"), pending to setOf("existing.debt")))
        assertFalse(FreezeFirewall.prepareBoot(prefs, -1))
        assertTrue(prefs.committed.isEmpty())
        assertTrue(FreezeFirewall.prepareBoot(prefs, 21))
        assertEquals(setOf("existing.debt"), prefs.getStringSet(pending, null))
        assertEquals(21, prefs.getInt(boot, -1))
    }

    @Test fun interruptedBootTransactionRetainsTheOldBootForTheNextAttempt() {
        val original = mapOf(boot to 20, owners to setOf("frozen"), pending to emptySet<String>(),
            verified to setOf("frozen"))
        val prefs = MemoryPreferences(original)
        prefs.failNextCommit = true
        assertFalse(FreezeFirewall.prepareBoot(prefs, 21))
        assertEquals(original, prefs.all)
        assertTrue(prefs.committed.isEmpty())
        assertTrue(FreezeFirewall.prepareBoot(prefs, 21))
        assertEquals(21, prefs.getInt(boot, -1))
        assertEquals(setOf("frozen"), prefs.getStringSet(pending, null))
        assertEquals(emptySet<String>(), prefs.getStringSet(verified, null))
    }

    private class MemoryPreferences(initial: Map<String, Any?>) : SharedPreferences {
        private val values = initial.toMutableMap()
        val committed = mutableListOf<Map<String, Any?>>()
        var failNextCommit = false
        var failAfterMemoryWrite = false
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val writes = linkedMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clear = false
            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { writes[key] = value }
            override fun putStringSet(key: String, value: MutableSet<String>?): SharedPreferences.Editor = apply { writes[key] = value?.toSet() }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { writes[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { writes[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { writes[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { writes[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { removed.add(key) }
            override fun clear(): SharedPreferences.Editor = apply { clear = true }
            override fun commit(): Boolean {
                if (failNextCommit) {
                    failNextCommit = false
                    return false
                }
                if (clear) values.clear()
                removed.forEach(values::remove)
                values.putAll(writes)
                if (failAfterMemoryWrite) {
                    failAfterMemoryWrite = false
                    return false
                }
                committed.add(values.toMap())
                return true
            }
            override fun apply() { commit() }
        }
    }
}
