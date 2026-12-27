package com.aistra.hail.ui

import com.aistra.hail.ui.apps.ListAdmission
import com.aistra.hail.ui.main.EntryRequest
import com.aistra.hail.ui.settings.SettingsArea
import org.junit.Assert.*
import org.junit.Test

class WorkspaceRoutesTest {
    @Test fun asusBatteryRequestRequiresAsusAndTakesPrecedenceOverAnAmbiguousRequest() {
        assertNull(EntryRequest.resolve(true, false, false))
        assertEquals(EntryRequest.FIREWALL, EntryRequest.resolve(true, true, false))
        assertEquals(EntryRequest.BATTERY, EntryRequest.resolve(true, true, true))
        assertEquals(EntryRequest.FIREWALL, EntryRequest.resolve(false, true, true))
        assertNull(EntryRequest.resolve(false, false, true))
    }

    @Test fun neitherNotificationCanNavigateWhileLockedPausedOrSavingState() {
        EntryRequest.entries.forEach { request ->
            assertFalse(request.ready(resumed = true, stateSaved = false, locked = true))
            assertFalse(request.ready(resumed = false, stateSaved = false, locked = false))
            assertFalse(request.ready(resumed = true, stateSaved = true, locked = false))
            assertTrue(request.ready(resumed = true, stateSaved = false, locked = false))
        }
    }

    @Test fun bulkOperationsRejectStaleQueriesLoadsAndUncommittedDiffs() {
        val full = listOf("mail", "game")
        val hits = listOf("mail")
        assertNull(ListAdmission.visible("mail", "", false, full, full))
        assertNull(ListAdmission.visible("mail", "mail", true, hits, hits))
        assertNull(ListAdmission.visible("mail", "mail", false, hits, full))
        assertNull(ListAdmission.visible("", "", false, null, full))
        assertEquals(emptyList<String>(), ListAdmission.visible<String>("X", "X", false, emptyList(), emptyList()))
    }

    @Test fun aLaterScanCannotBroadenTheReview() {
        val matches = mutableListOf("a")
        val captured = ListAdmission.visible("a", "a", false, matches, matches)
        matches.add("b")
        assertEquals(listOf("a"), captured)
    }

    @Test fun finalStateFilterCannotBeTurnedOffButInvalidSavedStateCanRecover() {
        assertFalse(ListAdmission.stateAllowed(true, false, true, false))
        assertFalse(ListAdmission.stateAllowed(false, false, false, true))
        assertTrue(ListAdmission.stateAllowed(false, false, true, true))
        assertTrue(ListAdmission.stateAllowed(true, true, false, false))
    }

    @Test fun everySettingsSectionIsAvailableInAllAndIndividually() {
        val areas = SettingsArea.entries.filterNot { it == SettingsArea.ALL }
        assertEquals(6, areas.size)
        assertTrue(areas.all(SettingsArea.ALL::shows))
        areas.forEach { section -> assertEquals(listOf(section), areas.filter(section::shows)) }
    }
}
