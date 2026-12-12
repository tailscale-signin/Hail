package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test

class DecisionLogRetentionTest {
    @Test fun rotatedPrefixIsDistinctFromMissingRecordsInsideTheRetainedRange() {
        val coverage = DecisionLogRetention()
        listOf(14659L, 14660L, 14663L).forEach { coverage.observe("session", it) }
        val range = coverage.ranges().single()
        assertEquals(14659L, range.firstSequence)
        assertEquals(14663L, range.lastSequence)
        assertEquals(14658L, range.missingPrefixEvents)
        assertEquals(2L, range.sequenceGaps)
        assertEquals(3, range.retainedEvents)
        assertTrue(coverage.prefixTruncated())
    }

    @Test fun sequenceRestartsInANewSessionAreNotTreatedAsDroppedEvents() {
        val coverage = DecisionLogRetention()
        (1L..3L).forEach { coverage.observe("first", it) }
        (1L..2L).forEach { coverage.observe("second", it) }
        assertEquals(5, coverage.retainedEvents)
        assertFalse(coverage.prefixTruncated())
        assertTrue(coverage.ranges().all { it.sequenceGaps == 0L && it.outOfOrderEvents == 0 })
    }

    @Test fun duplicatesAndReorderingAreReportedWithoutNegativeGapCounts() {
        val coverage = DecisionLogRetention()
        listOf(1L, 3L, 2L, 3L, 4L).forEach { coverage.observe("session", it) }
        val range = coverage.ranges().single()
        assertEquals(1L, range.sequenceGaps)
        assertEquals(2, range.outOfOrderEvents)
        assertEquals(4L, range.lastSequence)
        val saved = coverage.ranges()
        coverage.observe("session", 5L)
        assertEquals(4L, saved.single().lastSequence)
    }

    @Test fun invalidSequenceMetadataIsRejected() {
        val coverage = DecisionLogRetention()
        assertThrows(IllegalArgumentException::class.java) { coverage.observe("", 1) }
        assertThrows(IllegalArgumentException::class.java) { coverage.observe("session", 0) }
    }
}
