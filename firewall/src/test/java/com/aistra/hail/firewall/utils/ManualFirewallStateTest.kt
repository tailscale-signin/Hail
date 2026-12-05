package com.aistra.hail.firewall.utils

import android.content.SharedPreferences
import com.aistra.hail.firewall.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test

class ManualFirewallStateTest {
    @Test fun partialCompletionPreservesSelectedAppsAndDurablePendingTargets() {
        val prefs = MemoryPreferences()
        prefs.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, setOf("a", "b")).commit()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b"), emptySet(), setOf("a"), emptySet())
        ManualFirewallState.recordRetryability(prefs, mapOf("b" to "[UID_BATCH_READBACK]"))
        assertEquals(setOf("a", "b"), prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, mutableSetOf()))
        assertEquals(setOf("a", "b"), ManualFirewallState.requestedKeys(prefs))
        assertEquals(setOf("a"), ManualFirewallState.verifiedKeys(prefs))
        assertEquals(setOf("b"), ManualFirewallState.pendingBlocks(prefs))
        assertEquals(setOf("b"), ManualFirewallState.retryableKeys(prefs))
        assertEquals(FirewallProtectionState.PARTIAL, ManualFirewallState.protection(prefs))
    }

    @Test fun scopeAndInvalidationBecomeVisibleInOneCommit() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b"), emptySet(), setOf("a", "b"), emptySet())
        prefs.committed.clear()
        ManualFirewallState.recordScopeRequest(prefs, "a", MainActivity.KEY_MOBILE_ONLY_APPS, setOf("a"))
        assertEquals(1, prefs.committed.size)
        val transaction = prefs.committed.single()
        assertEquals(setOf("a"), transaction[MainActivity.KEY_MOBILE_ONLY_APPS])
        assertEquals(setOf("a"), transaction[ManualFirewallState.KEY_PENDING_SCOPES])
        assertEquals(setOf("a"), transaction[ManualFirewallState.KEY_PENDING_BLOCKS])
        assertEquals(setOf("b"), transaction[ManualFirewallState.KEY_VERIFIED])
        assertEquals(setOf("a", "b"), transaction[ManualFirewallState.KEY_REQUESTED])
    }

    @Test fun permanentFailureDoesNotReceiveAutomaticRetries() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("transient", "conflict"), emptySet(), intent = true)
        ManualFirewallState.recordRetryability(prefs, mapOf(
            "transient" to "[UID_READBACK_UNAVAILABLE]", "conflict" to "[UID_RULE_CONFLICT]"))
        assertEquals(setOf("transient"), ManualFirewallState.retryableKeys(prefs))
        assertEquals(setOf("transient", "conflict"), ManualFirewallState.pendingBlocks(prefs))
    }

    @Test fun stopIntentCancelsDeniesWhileKeepingOutstandingCleanup() {
        val prefs = MemoryPreferences()
        ManualFirewallState.recordRequest(prefs, setOf("a", "b"), emptySet(), intent = true)
        ManualFirewallState.recordResults(prefs, setOf("a", "b"), emptySet(), setOf("a"), emptySet())
        ManualFirewallState.recordRequest(prefs, emptySet(), setOf("a", "b"), intent = false, replace = true)
        assertFalse(ManualFirewallState.intent(prefs))
        assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        assertEquals(setOf("a", "b"), ManualFirewallState.pendingAllows(prefs))
        assertEquals(FirewallProtectionState.FAILED, ManualFirewallState.protection(prefs))
    }

    @Test fun legacyActivePackagesAreNotManualVerificationEvidence() {
        val prefs = MemoryPreferences()
        prefs.edit().putBoolean(MainActivity.KEY_FIREWALL_ENABLED, true)
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, setOf("possibly.automatic")).commit()
        assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
        assertEquals(FirewallProtectionState.RECOVERING, ManualFirewallState.protection(prefs))
    }

    private class MemoryPreferences : SharedPreferences {
        private val values = linkedMapOf<String, Any?>()
        val committed = mutableListOf<Map<String, Any?>>()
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
                if (clear) values.clear()
                removed.forEach(values::remove)
                values.putAll(writes)
                committed.add(values.toMap())
                return true
            }
            override fun apply() { commit() }
        }
    }
}
