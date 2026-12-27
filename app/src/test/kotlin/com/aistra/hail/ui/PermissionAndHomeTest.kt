package com.aistra.hail.ui

import com.aistra.hail.app.ModeRequests
import com.aistra.hail.ui.home.HomeLibrary
import org.junit.Assert.*
import org.junit.Test

class PermissionAndHomeTest {
    @Test fun islandResultIsConsumedOnceOnGrantOrDenial() {
        val requests = ModeRequests()
        val results = mutableListOf<Boolean>()
        for (granted in listOf(false, true)) {
            assertTrue(requests.beginIsland(requests.next()) { results += it })
            requests.finishIsland(granted)
            requests.finishIsland(!granted)
        }
        assertEquals(listOf(false, true), results)
    }

    @Test fun lateGrantCannotSelectOldModeOrAuthorizeADifferentMode() {
        val requests = ModeRequests()
        val old = requests.next()
        assertTrue(requests.beginIsland(old) { fail() })
        val current = requests.next()
        assertFalse(requests.current(old))
        assertFalse(requests.beginIsland(current) { fail() })
        requests.finishIsland(true)
        assertTrue(requests.beginIsland(current) { assertTrue(it) })
        requests.finishIsland(true)
    }

    @Test fun stoppingTheViewInvalidatesAllPendingGrants() {
        val requests = ModeRequests()
        val ticket = requests.next()
        requests.beginIsland(ticket) { fail() }
        requests.stop()
        requests.finishIsland(true)
        assertFalse(requests.current(ticket))
        assertFalse(requests.beginIsland(ticket) { fail() })
    }

    @Test fun scopeUpdatesPreserveOtherGrantsAndAreIdempotent() {
        val existing = arrayOf("other", "another")
        val granted = ModeRequests.withScope(existing, "package")
        assertEquals(listOf("other", "another", "package"), granted.toList())
        assertSame(granted, ModeRequests.withScope(granted, "package"))
    }

    @Test fun clipboardIsTrimmedAndDeduplicatedInOrder() {
        assertEquals(listOf("x.y", "com.second_2"),
            HomeLibrary.packages(listOf(" x.y ", "com.second_2", "x.y")))
    }

    @Test fun invalidTrailingItemRejectsWholeClipboard() {
        for (invalid in listOf(null, "", 5, ".invalid", "app..name", "x/y", "x".repeat(256))) {
            try {
                HomeLibrary.packages(listOf("app.valid", invalid))
                fail("Invalid clipboard item accepted")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun tagsWithTheSameHashCanCoexistAndZeroIsReserved() {
        val first = HomeLibrary.freshTagId("FB", emptySet())
        val second = HomeLibrary.freshTagId("Ea", setOf(first))
        assertTrue(first != second)
        assertTrue(HomeLibrary.freshTagId("", emptySet()) != 0)
    }

    @Test fun staleRowsCannotExpandBulkActionTargets() {
        val shown = listOf("one")
        assertFalse(HomeLibrary.matches(shown, setOf("one", "new"), false))
        assertFalse(HomeLibrary.matches(shown, setOf("new"), true))
        assertTrue(HomeLibrary.matches(shown, setOf("one", "new"), true))
        assertTrue(HomeLibrary.matches(shown, setOf("one"), false))
    }
}
