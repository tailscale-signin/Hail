package com.aistra.hail.firewall.trackers.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TrackerCatalogImportTaskTest {
    @Test fun observerRecreationDuringCommitDoesNotRetryAndReceivesOriginalResult() = runBlocking {
        val ownerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val committedRevision = CompletableDeferred<Long>()
        var imports = 0
        val task = TrackerCatalogImportTask(ownerScope) {
            assertEquals("content://selected/catalog", it)
            imports++
            committedRevision.await()
        }
        try {
            val oldObserver = launch(Dispatchers.Unconfined) { task.state.collect {} }
            assertTrue(task.start("content://selected/catalog"))
            assertEquals(TrackerCatalogImportTask.State.Importing, task.state.value)
            oldObserver.cancelAndJoin() // Activity is destroyed; the retained owner remains.
            task.restoreOutcome(0L) // Saved state predates the result.
            assertFalse(task.start("content://selected/catalog"))
            val nextResult = CompletableDeferred<TrackerCatalogImportTask.State>()
            val newObserver = launch(Dispatchers.Unconfined) {
                nextResult.complete(task.state.first { it is TrackerCatalogImportTask.State.Installed })
            }
            committedRevision.complete(42L)
            assertEquals(TrackerCatalogImportTask.State.Installed(42L), nextResult.await())
            assertEquals(1, imports)
            newObserver.join()
        } finally {
            ownerScope.cancel()
        }
    }

    @Test fun resultProducedWithoutObserverSurvivesLaterAttachmentAndStaleSavedState() = runBlocking {
        val ownerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var imports = 0
        val task = TrackerCatalogImportTask(ownerScope) { imports++; 12L }
        try {
            assertTrue(task.start("content://selected/catalog"))
            task.restoreOutcome(-1L)
            assertEquals(TrackerCatalogImportTask.State.Installed(12L), task.state.first())
            assertFalse(task.start("content://selected/catalog"))
            assertEquals(1, imports)
        } finally {
            ownerScope.cancel()
        }
    }

    @Test fun rejectionIsRetainedWithoutRetryAndSavedSuccessCannotReplaceIt() = runBlocking {
        val ownerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var imports = 0
        val task = TrackerCatalogImportTask(ownerScope) { imports++; throw IllegalArgumentException("Invalid signature") }
        try {
            assertTrue(task.start("content://selected/catalog"))
            task.restoreOutcome(12L)
            assertEquals(TrackerCatalogImportTask.State.Rejected, task.state.first())
            assertFalse(task.start("content://selected/catalog"))
            assertEquals(1, imports)
        } finally {
            ownerScope.cancel()
        }
    }

    @Test fun restoredTerminalResultDoesNotReopenDocumentOrOverwriteRunningTask() = runBlocking {
        val ownerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val completion = CompletableDeferred<Long>()
        var imports = 0
        try {
            val restored = TrackerCatalogImportTask(ownerScope) { imports++; 8L }
            restored.restoreOutcome(7L)
            assertFalse(restored.start("content://selected/catalog"))
            assertEquals(TrackerCatalogImportTask.State.Installed(7L), restored.state.first())
            assertEquals(0, imports)

            val running = TrackerCatalogImportTask(ownerScope) { imports++; completion.await() }
            assertTrue(running.start("content://selected/catalog"))
            running.restoreOutcome(7L)
            assertEquals(TrackerCatalogImportTask.State.Importing, running.state.value)
            completion.complete(8L)
            assertEquals(TrackerCatalogImportTask.State.Installed(8L), running.state.first())
            assertEquals(1, imports)
        } finally {
            ownerScope.cancel()
        }
    }
}
