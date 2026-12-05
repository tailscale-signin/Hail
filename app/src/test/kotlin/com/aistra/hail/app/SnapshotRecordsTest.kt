package com.aistra.hail.app

import com.aistra.hail.utils.RefreshSignals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SnapshotRecordsTest {
    private data class Record(val installed: Boolean = true, val revision: Int = 0,
                              val hasMetadata: Boolean = true)

    private fun cleanJournal() = SnapshotInvalidations().apply { commit(requireNotNull(request())) }

    @Test fun hundredsOfBroadcastsProduceOneInventoryAndAllLatestRows() = runTest {
        val journal = cleanJournal()
        val signals = RefreshSignals()
        val backend = (0 until 353).associate { "app.$it" to Record() }.toMutableMap()
        var displayed = backend.toMap()
        var inventoryReads = 0
        var directReads = 0
        var publications = 0
        backgroundScope.launch {
            signals.changes.collect {
                val request = requireNotNull(journal.request())
                displayed = refreshSnapshotRecords(displayed, request, displayed.keys, Record::installed,
                    inventory = { inventoryReads++; backend.toMap() },
                    find = { directReads++; backend[it] })
                assertTrue(journal.commit(request))
                publications++
            }
        }
        runCurrent()
        for (pkg in backend.keys.toList()) {
            backend[pkg] = Record(revision = 1)
            journal.invalidate(listOf(pkg))
            signals.request(coalesce = true)
            runCurrent()
            advanceTimeBy(1)
        }
        assertEquals(0, publications)
        advanceTimeBy(150)
        runCurrent()
        assertEquals(1, publications)
        assertEquals(1, inventoryReads)
        assertEquals(0, directReads)
        assertEquals(backend, displayed)
        assertNull(journal.request())
    }

    @Test fun eventDuringBulkReadReplaysOnlyTheNewerPackageWithoutRepeatingTheInventory() = runTest {
        val journal = cleanJournal()
        val previous = (0 until 353).associate { "app.$it" to Record() }
        val backend = previous.mapValues { Record(revision = 1) }.toMutableMap()
        journal.invalidate(backend.keys)
        var inventoryReads = 0
        var directReads = 0
        val bulk = requireNotNull(journal.request())
        val completed = refreshSnapshotRecords(previous, bulk, previous.keys, Record::installed,
            inventory = {
                inventoryReads++
                backend.toMap().also {
                    backend["app.42"] = Record(revision = 2)
                    journal.invalidate(listOf("app.42"), metadataChanged = true)
                }
            }, find = { directReads++; backend[it] })
        assertFalse(journal.commit(bulk))
        val following = requireNotNull(journal.request())
        assertEquals(mapOf("app.42" to true), following.packages)
        val current = refreshSnapshotRecords(completed, following, previous.keys, Record::installed,
            inventory = { inventoryReads++; backend.toMap() },
            find = { directReads++; backend[it] })
        assertTrue(journal.commit(following))
        assertEquals(1, inventoryReads)
        assertEquals(1, directReads)
        assertEquals(backend, current)
    }

    @Test fun continuingLateChangesDoNotRereadPreviouslyCompletedPackages() = runTest {
        val journal = cleanJournal()
        val backend = (0 until 353).associate { "app.$it" to Record(revision = 1) }
        var current = backend.mapValues { Record() }
        var inventoryReads = 0
        val directReads = mutableListOf<String>()
        journal.invalidate(listOf("app.0"))
        while (true) {
            val request = journal.request() ?: break
            current = refreshSnapshotRecords(current, request, current.keys, Record::installed,
                inventory = { inventoryReads++; backend }, find = { pkg ->
                    directReads += pkg
                    val index = pkg.substringAfter('.').toInt()
                    if (index < 352) journal.invalidate(listOf("app.${index + 1}"))
                    backend[pkg]
                })
            journal.commit(request)
        }
        assertEquals(0, inventoryReads)
        assertEquals(353, directReads.size)
        assertEquals(353, directReads.toSet().size)
        assertEquals(backend, current)
    }

    @Test fun bulkDeltaStillChecksDirtyPackagesOmittedByTheOemOutsideHome() = runTest {
        val journal = cleanJournal()
        val previous = (0 until 12).associate { "app.$it" to Record() }
        val backend = previous.mapValues { Record(revision = 1) }
        val omitted = "app.7"
        journal.invalidate((0 until 8).map { "app.$it" })
        val directReads = mutableListOf<String>()
        var inventoryReads = 0
        val request = requireNotNull(journal.request())
        val current = refreshSnapshotRecords(previous, request, listOf("app.0"), Record::installed,
            inventory = { inventoryReads++; backend - omitted },
            find = { directReads += it; backend[it] })
        assertTrue(journal.commit(request))
        assertEquals(1, inventoryReads)
        assertEquals(listOf(omitted), directReads)
        assertEquals(previous + backend.filterKeys { it in request.packages }, current)
    }

    @Test fun warmEightAndHundredsOfInstalledChangesLeaveUnrelatedRetainedRecordsAlone() = runTest {
        for (count in listOf(8, 353)) {
            val retained = (0 until 64).associate { "retained.$it" to Record(installed = false) }
            val changed = (0 until count).associate { "changed.$it" to Record() }
            val previous = retained + changed + ("unchanged" to Record())
            val updated = changed.mapValues { Record(revision = 1) }
            val journal = cleanJournal().apply { invalidate(changed.keys) }
            val request = requireNotNull(journal.request())
            // Large deltas must preserve the original full-snapshot age and reset semantics.
            assertFalse(request.full)
            val inventories = mutableListOf<Boolean>()
            val directReads = mutableListOf<String>()
            val current = refreshSnapshotRecords(previous, request, previous.keys, Record::installed,
                inventory = { includeRetained ->
                    inventories += includeRetained
                    updated + ("unchanged" to Record(revision = 99)) + ("not-requested" to Record())
                }, find = { directReads += it; null })
            assertTrue(journal.commit(request))
            assertEquals(listOf(false), inventories)
            assertTrue(directReads.isEmpty())
            assertEquals(previous + updated, current)
            retained.keys.forEach { assertSame(previous[it], current[it]) }
            assertSame(previous["unchanged"], current["unchanged"])
            assertFalse(current.containsKey("not-requested"))
        }
    }

    @Test fun warmBulkDeltaDirectlyRechecksOnlyItsDirtyRetainedAndMissingPackages() = runTest {
        val unrelated = (0 until 64).associate { "unrelated.$it" to Record(installed = false) }
        val changed = (0 until 8).associate { "changed.$it" to Record() }
        val previous = unrelated + changed + mapOf("retained" to Record(installed = false),
            "omitted" to Record(), "removed" to Record())
        val updated = changed.mapValues { Record(revision = 1) }
        val directlyObserved = mapOf("retained" to Record(installed = false, revision = 2),
            "omitted" to Record(revision = 2))
        val journal = cleanJournal().apply {
            invalidate(changed.keys + setOf("retained", "omitted", "removed"))
        }
        val request = requireNotNull(journal.request())
        val inventories = mutableListOf<Boolean>()
        val directReads = mutableListOf<String>()
        val current = refreshSnapshotRecords(previous, request, previous.keys, Record::installed,
            inventory = { includeRetained ->
                inventories += includeRetained
                // The local inventory can contain retained metadata; it is not installed evidence.
                updated + ("retained" to Record(installed = false))
            }, find = { directReads += it; directlyObserved[it] })
        assertTrue(journal.commit(request))
        assertEquals(listOf(false), inventories)
        assertEquals(setOf("retained", "omitted", "removed"), directReads.toSet())
        assertEquals(3, directReads.size)
        assertEquals((previous + updated + directlyObserved) - "removed", current)
        unrelated.keys.forEach { assertSame(previous[it], current[it]) }
    }

    @Test fun rootBulkDeltaAvoidsMaterializingUnrelatedDisabledPackageSettings() = runTest {
        val unrelated = (0 until 353).associate { "disabled.$it" to Record() }
        val changed = (0 until 8).associate { "changed.$it" to Record() }
        val previous = unrelated + changed
        val updated = changed.mapValues { Record(revision = 1) }
        val journal = cleanJournal().apply { invalidate(changed.keys) }
        val request = requireNotNull(journal.request())
        val directReads = mutableListOf<String>()
        val current = refreshSnapshotRecords(previous, request, previous.keys, Record::installed,
            allowBulkInventory = false,
            inventory = { fail("Root deltas must not materialize settings for unrelated disabled apps"); emptyMap() },
            find = { directReads += it; updated[it] })
        assertTrue(journal.commit(request))
        assertEquals(changed.keys, directReads.toSet())
        assertEquals(8, directReads.size)
        assertEquals(previous + updated, current)
        unrelated.keys.forEach { assertSame(previous[it], current[it]) }
    }

    @Test fun trueFullResetStillRefreshesRetainedRecordsAndIgnoresTheBulkOptOut() = runTest {
        val previous = (0 until 64).associate { "retained.$it" to Record(installed = false) } +
            ("no-longer-present" to Record())
        val updated = previous.filterKeys { it.startsWith("retained.") }
            .mapValues { Record(installed = false, revision = 1) }
        val journal = cleanJournal().apply { invalidate() }
        val request = requireNotNull(journal.request())
        val inventories = mutableListOf<Boolean>()
        val directReads = mutableListOf<String>()
        val current = refreshSnapshotRecords(previous, request, updated.keys, Record::installed,
            allowBulkInventory = false,
            inventory = { includeRetained -> inventories += includeRetained; updated },
            find = { directReads += it; updated[it] })
        assertTrue(journal.commit(request))
        assertEquals(listOf(true), inventories)
        assertEquals(updated.keys, directReads.toSet())
        assertEquals(64, directReads.size)
        assertEquals(updated, current)
        assertFalse(current.containsKey("no-longer-present"))
    }

    @Test fun fullAndBulkReadsRecoverMetadataForInstalledInventoryPlaceholders() = runTest {
        for (full in listOf(true, false)) {
            val previous = (0 until 8).associate { "app.$it" to Record() }
            val updated = previous.mapValues { Record(revision = 1) }
            val journal = if (full) SnapshotInvalidations() else cleanJournal().apply { invalidate(previous.keys) }
            val request = requireNotNull(journal.request())
            val directReads = mutableListOf<String>()
            val inventories = mutableListOf<Boolean>()
            val current = refreshSnapshotRecords(previous, request, previous.keys,
                installed = { it.installed && it.hasMetadata },
                inventory = { includeRetained ->
                    inventories += includeRetained
                    updated + ("app.0" to Record(hasMetadata = false))
                }, find = { directReads += it; updated[it] })
            assertTrue(journal.commit(request))
            assertEquals(listOf(full), inventories)
            assertEquals(listOf("app.0"), directReads)
            assertEquals(updated, current)
        }
    }

    @Test fun retainedAndMissingManagedEntriesKeepTheirDirectCurrentUserFallback() = runTest {
        val journal = SnapshotInvalidations()
        val listed = mapOf("installed" to Record(), "retained" to Record(installed = false))
        val direct = mapOf("retained" to Record(revision = 2), "omitted" to Record(revision = 3))
        val requested = mutableListOf<String>()
        val current = refreshSnapshotRecords(null, requireNotNull(journal.request()),
            listOf("installed", "retained", "omitted", "absent"), Record::installed,
            inventory = { listed }, find = { requested += it; direct[it] })
        assertEquals(listOf("retained", "omitted", "absent"), requested)
        assertEquals(listed + direct, current)
        assertFalse(current.containsKey("absent"))
    }

    @Test fun backendResetDuringTargetedReadForcesAFreshInventory() = runTest {
        val journal = cleanJournal()
        val previous = mapOf("old" to Record())
        journal.invalidate(listOf("old"))
        val targeted = requireNotNull(journal.request())
        val interim = refreshSnapshotRecords(previous, targeted, emptySet(), Record::installed,
            inventory = { fail("Targeted read must not scan the inventory"); emptyMap() },
            find = { journal.invalidate(); Record(revision = 1) })
        assertFalse(journal.commit(targeted))
        var inventoryReads = 0
        val reset = requireNotNull(journal.request())
        val backend = mapOf("new-profile" to Record(revision = 2))
        val current = refreshSnapshotRecords(interim, reset, emptySet(), Record::installed,
            inventory = { inventoryReads++; backend },
            find = { fail("No managed or dirty missing package needs a direct lookup"); null })
        assertTrue(journal.commit(reset))
        assertEquals(1, inventoryReads)
        assertEquals(backend, current)
    }
}
