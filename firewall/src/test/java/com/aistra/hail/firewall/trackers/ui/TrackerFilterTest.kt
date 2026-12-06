package com.aistra.hail.firewall.trackers.ui

import com.aistra.hail.firewall.trackers.Tracker
import com.aistra.hail.firewall.trackers.TrackerScanner.ScanResult
import org.junit.Assert.*
import org.junit.Test

class TrackerFilterTest {
    private val analytics = Tracker(1, "Example analytics", listOf("analytics", "advertising"), "", listOf("example.analytics"))
    private val push = Tracker(2, "Example push", listOf("push"), "", listOf("example.push"), isTracker = false)

    @Test fun incompleteOrMissingScansAreNeverACompletedCleanResult() {
        listOf(null, ScanResult.Failed, ScanResult.Success(emptyList(), complete = false)).forEach { result ->
            assertFalse(TrackerFilter.NO_KNOWN.matches(result))
            assertTrue(TrackerFilter.INCOMPLETE.matches(result))
        }
        val completed = ScanResult.Success(emptyList(), complete = true)
        assertTrue(TrackerFilter.NO_KNOWN.matches(completed))
        assertFalse(TrackerFilter.INCOMPLETE.matches(completed))
    }

    @Test fun overlappingPurposesDoNotInflateTotalsOrTurnLibrariesIntoTrackers() {
        val result = ScanResult.Success(listOf(analytics, analytics, push))
        assertEquals(1, TrackerPresentation.trackerCount(result))
        assertEquals(2, TrackerPresentation.sdkCount(result))
        assertTrue(TrackerFilter.ADVERTISING.matches(result))
        assertTrue(TrackerFilter.ANALYTICS.matches(result))
        assertTrue(TrackerFilter.PUSH.matches(result))
        val libraryOnly = ScanResult.Success(listOf(push))
        assertEquals(0, TrackerPresentation.trackerCount(libraryOnly))
        assertFalse(TrackerFilter.DETECTED.matches(libraryOnly))
        assertFalse(TrackerFilter.TRACKING.matches(libraryOnly))
        assertTrue(TrackerFilter.SDK_MATCHES.matches(libraryOnly))
        assertTrue(TrackerFilter.NO_KNOWN.matches(libraryOnly))
    }

    @Test fun changesAndUnknownSortRemainDistinctFromZero() {
        assertEquals(-1, TrackerPresentation.trackerCount(null))
        assertEquals(-1, TrackerPresentation.trackerCount(ScanResult.Failed))
        assertEquals(0, TrackerPresentation.trackerCount(ScanResult.Success(emptyList())))
        assertFalse(TrackerFilter.CHANGED.matches(ScanResult.Success(listOf(analytics))))
        assertTrue(TrackerFilter.CHANGED.matches(ScanResult.Success(listOf(analytics), addedIds = setOf(1))))
        assertTrue(TrackerFilter.CHANGED.matches(ScanResult.Success(emptyList(), removedIds = setOf(1))))
    }
}
