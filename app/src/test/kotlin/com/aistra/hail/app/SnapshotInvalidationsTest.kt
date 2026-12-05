package com.aistra.hail.app

import org.junit.Assert.*
import org.junit.Test

class SnapshotInvalidationsTest {
    @Test fun completedInventoryIsReusableWhileOnlyNewerPackageChangesRemainDirty() {
        val journal = SnapshotInvalidations()
        val reading = requireNotNull(journal.request())
        journal.invalidate(listOf("example.new"), metadataChanged = true)
        assertFalse(journal.commit(reading))
        val replacement = requireNotNull(journal.request())
        assertFalse(replacement.full)
        assertEquals(true, replacement.packages["example.new"])
        assertTrue(journal.commit(replacement))
        assertNull(journal.request())
    }

    @Test fun stateOnlyChangesRemainTargetedAndNeverEraseMetadataInvalidation() {
        val journal = SnapshotInvalidations()
        assertTrue(journal.commit(requireNotNull(journal.request())))
        journal.invalidate(listOf("example.first"))
        journal.invalidate(listOf("example.second"), metadataChanged = true)
        journal.invalidate(listOf("example.second"))
        val request = requireNotNull(journal.request())
        assertFalse(request.full)
        assertEquals(mapOf("example.first" to false, "example.second" to true), request.packages)
    }

    @Test fun backendOrUserResetSupersedesAnInFlightTargetedRead() {
        val journal = SnapshotInvalidations()
        journal.commit(requireNotNull(journal.request()))
        journal.invalidate(listOf("example.one"))
        val targeted = requireNotNull(journal.request())
        journal.invalidate()
        assertFalse(journal.commit(targeted))
        assertTrue(requireNotNull(journal.request()).full)
    }

    @Test fun roleRefreshDoesNotRequestPackageReadsAndSurvivesAnOlderRead() {
        val journal = SnapshotInvalidations()
        journal.commit(requireNotNull(journal.request()))
        journal.invalidateRoles()
        val roles = requireNotNull(journal.request())
        assertFalse(roles.full)
        assertTrue(roles.packages.isEmpty())
        journal.invalidateRoles()
        assertFalse(journal.commit(roles))
        assertTrue(journal.commit(requireNotNull(journal.request())))
        assertNull(journal.request())
    }

    @Test fun samePackageMetadataChangeAfterReadIsNeverConsumedByTheOlderStateRead() {
        val journal = SnapshotInvalidations()
        journal.commit(requireNotNull(journal.request()))
        journal.invalidate(listOf("example.one"))
        val reading = requireNotNull(journal.request())
        journal.invalidate(listOf("example.one"), metadataChanged = true)
        assertFalse(journal.commit(reading))
        val following = requireNotNull(journal.request())
        assertEquals(mapOf("example.one" to true), following.packages)
        assertTrue(journal.commit(following))
        assertNull(journal.request())
    }

    @Test fun newerFullRefreshSurvivesCompletionOfAnOlderFullRead() {
        val journal = SnapshotInvalidations()
        val reading = requireNotNull(journal.request())
        journal.invalidate()
        assertFalse(journal.commit(reading))
        assertTrue(requireNotNull(journal.request()).full)
    }
}
