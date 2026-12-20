package com.aistra.hail.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatterySelectionReviewTest {
    @Test fun oneAppOffersOnlyTheApplicableAction() {
        val add = BatterySelectionReview(listOf("app"), emptySet())
        assertEquals(listOf("app"), add.toAdd)
        assertTrue(add.toRemove.isEmpty())
        val remove = BatterySelectionReview(listOf("app"), setOf("app"))
        assertEquals(listOf("app"), remove.toRemove)
        assertTrue(remove.toAdd.isEmpty())
    }

    @Test fun mixedActionsAreDisjointDeduplicatedAndBoundToTheReviewedSelection() {
        val selected = mutableListOf("one", "two", "one", "three")
        val marked = mutableSetOf("two", "outside")
        val review = BatterySelectionReview(selected, marked)
        selected += "late"
        marked += "three"
        assertEquals(3, review.size)
        assertEquals(listOf("one", "three"), review.toAdd)
        assertEquals(listOf("two"), review.toRemove)
    }

    @Test fun emptySelectionCannotRemoveOtherApps() {
        assertEquals(0, BatterySelectionReview(emptyList(), setOf("outside")).size)
    }
}
