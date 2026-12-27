package com.aistra.hail.app

import com.aistra.hail.services.AutoFreezeState
import com.aistra.hail.work.DeferredTarget
import org.junit.Assert.*
import org.junit.Test

class AutomationWiringTest {
    @Test fun onlyTheExplicitUnfreezeChoiceCanProduceABulkThaw() {
        val actions = mapOf(
            HailData.ACTION_FREEZE_ALL to HailApi.ACTION_FREEZE_ALL,
            HailData.ACTION_FREEZE_NON_WHITELISTED to HailApi.ACTION_FREEZE_NON_WHITELISTED,
            HailData.ACTION_LOCK to HailApi.ACTION_LOCK,
            HailData.ACTION_LOCK_FREEZE to HailApi.ACTION_LOCK_FREEZE,
            HailData.ACTION_UNFREEZE_ALL to HailApi.ACTION_UNFREEZE_ALL
        )
        actions.forEach { (key, expected) -> assertEquals(expected, HailApi.quickAction(key)) }
        listOf(HailData.ACTION_NONE, HailData.AUTO_FREEZE_AFTER_LOCK, "", "obsolete", "UNFREEZE_ALL",
            HailApi.ACTION_UNFREEZE_ALL).forEach { assertNull(HailApi.quickAction(it)) }
    }

    @Test fun listeningForNotificationsDoesNotRequireAStartedService() {
        val listener = AutoFreezeState.resolve(screenObserver = false, hasWhitelist = true, skipNotifying = true)
        assertTrue(listener.componentEnabled)
        assertFalse(listener.foreground)
        assertFalse(listener.notificationAction)
        assertNotEquals(listener, AutoFreezeState.resolve(false, true, false))
        assertFalse(AutoFreezeState.resolve(false, true, false).componentEnabled)
        assertTrue(AutoFreezeState.resolve(true, false, false).componentEnabled)
        assertTrue(AutoFreezeState.resolve(true, true, false).notificationAction)
        assertNotEquals(AutoFreezeState.resolve(true, false, true), AutoFreezeState.resolve(true, true, true))
    }

    @Test fun editingTheLibraryCannotMutateAnInFlightSelection() {
        val apps = mutableListOf(AppInfo("one"), AppInfo("two"), AppInfo("three", whitelisted = true))
        val inFlight = ManagedSelection(apps)
        apps[0].whitelisted = true
        apps.removeAt(1)
        val now = ManagedSelection(apps)
        assertTrue(inFlight.allowsAutoFreeze(listOf("one", "two")))
        assertFalse(inFlight.allowsAutoFreeze(listOf("three")))
        assertFalse(now.allowsAutoFreeze(listOf("one")))
        assertFalse(now.allowsAutoFreeze(listOf("two")))
        assertEquals(setOf("one", "three"), now.packages)
        assertEquals(setOf("one", "two", "three"), inFlight.packages)
    }

    @Test fun duplicateSelectionsNeverWeakenAWhitelist() {
        val selection = ManagedSelection(listOf(AppInfo("one", whitelisted = true), AppInfo("one")))
        assertEquals(setOf("one"), selection.packages)
        assertFalse(selection.allowsAutoFreeze(listOf("one")))
    }

    @Test fun deferredRequestsRejectMissingOrReusedPackageIdentities() {
        val target = DeferredTarget(1012345, 123456789L)
        assertTrue(target.matches(target.copy(), 10))
        assertFalse(target.matches(target.copy(), 0))
        assertFalse(target.matches(null, 10))
        assertFalse(target.matches(target.copy(installedAt = 123456999L), 10))
        assertFalse(target.matches(target.copy(uid = 1012346), 10))
        assertFalse(DeferredTarget(-1, 123L).validFor(0))
        assertFalse(DeferredTarget(12345, 0L).validFor(0))
    }

    @Test fun successRequiresEveryRequestedTargetAndNoPackageOrNetworkFailures() {
        val skipped = FreezeResult(emptySet(), emptySet(), emptySet(), emptySet())
        assertEquals("SKIPPED", skipped.operationStatus(2))
        val changed = skipped.copy(changed = setOf("first"))
        assertEquals("PARTIAL", changed.operationStatus(2))
        assertEquals("SUCCESS", changed.copy(unchanged = setOf("second")).operationStatus(2))
        val missing = skipped.copy(missing = setOf("first"))
        assertTrue(missing.hasFailures)
        assertEquals("FAILED", missing.operationStatus(1))
        val network = changed.copy(firewallFailures = mapOf("first" to "missing backend"))
        assertTrue(network.hasFailures)
        assertEquals("PARTIAL", network.operationStatus(1))
        assertFalse(changed.hasFailures)
    }
}
