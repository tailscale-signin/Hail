package com.aistra.hail.firewall.firewall

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Uses a disposable database, never the user's actual firewall journal or kernel rules. */
@RunWith(AndroidJUnit4::class)
class FirewallJournalStoreTest {
    private lateinit var directory: File
    private lateinit var file: File
    private var migrated = false
    private var legacy: String? = null
    private val stores = mutableListOf<FirewallJournalStore>()

    @Before fun createFixture() {
        directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "journal-test-${java.util.UUID.randomUUID()}").apply { check(mkdirs()) }
        file = File(directory, "ownership.db")
    }
    @After fun closeFixture() {
        stores.forEach { it.close() }
        directory.deleteRecursively()
    }
    private fun store() = FirewallJournalStore(file, { migrated }, { legacy }, { migrated = true; legacy = null })
        .also(stores::add)
    private val first = 10001 to 9
    private val second = 10002 to 12
    private fun owned(pending: Int? = null) = FirewallOwnership.Record(0, 2, pending, pending == 0, setOf("example.app"))

    @Test fun migratesLegacyAndRetainsPendingRecordsAcrossReopen() {
        legacy = JSONObject().put("boot", 5).put("chainOwned", true).put("rules", JSONArray().put(
            JSONObject().put("uid", 10001).put("chain", 9).put("baseline", 0).put("last", 2)
                .put("pending", 0).put("leased", true).put("keys", JSONArray(listOf("example.app"))))).toString()
        val original = store()
        val savedLegacy = legacy
        val inspected = checkNotNull(original.peek())
        assertEquals(5, inspected.boot)
        assertEquals(owned(0), inspected.records[first])
        assertFalse(migrated)
        assertEquals(savedLegacy, legacy)
        assertFalse(file.exists())
        val imported = original.load(5)
        assertTrue(migrated)
        assertNull(legacy)
        assertTrue(imported.chainOwned)
        assertEquals(owned(0), imported.records[first])
        assertEquals(imported, original.peek())
        original.close()
        val reopened = store()
        val pending = reopened.load(5)
        assertEquals(imported, pending)
        val restored = reopened.save(pending, true, emptyMap())
        assertTrue(restored.records.isEmpty())
    }

    @Test fun unchangedSaveDoesNotRewriteAndFailedTransactionRollsBackEveryRow() {
        val journal = store()
        val empty = journal.load(5)
        val before = journal.save(empty, true, mapOf(first to owned()))
        assertEquals(before.revision, journal.save(before, true, before.records).revision)
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("CREATE TRIGGER reject_fixture BEFORE INSERT ON rules WHEN NEW.uid=10002 BEGIN SELECT RAISE(ABORT,'fixture'); END")
        }
        assertThrows(Exception::class.java) {
            journal.save(before, false, mapOf(first to owned(0), second to owned()))
        }
        journal.close()
        assertEquals(before, store().load(5))
    }

    @Test fun staleWriterCannotDiscardAnotherOperationsRecoveryRecords() {
        val a = store()
        val b = store()
        val oldA = a.load(5)
        val oldB = b.load(5)
        a.save(oldA, true, mapOf(first to owned(0)))
        assertThrows(IllegalStateException::class.java) { b.save(oldB, false, mapOf(second to owned())) }
        assertEquals(mapOf(first to owned(0)), b.load(5).records)
    }

    @Test fun newBootDoesNotReuseOldKernelOwnership() {
        val journal = store()
        assertNull(journal.peek())
        assertFalse(file.exists())
        val previous = journal.save(journal.load(5), true, mapOf(first to owned(0)))
        journal.close()
        // An export after reboot still reports the old boot and retains every recovery row.
        assertEquals(previous, journal.peek())
        assertEquals(previous, store().peek())
        val rebooted = journal.load(6)
        assertFalse(rebooted.chainOwned)
        assertTrue(rebooted.records.isEmpty())
    }

    @Test fun missingOrCorruptMigratedDatabaseFailsClosedAndIsPreserved() {
        val journal = store()
        journal.load(5)
        journal.close()
        assertTrue(SQLiteDatabase.deleteDatabase(file))
        assertThrows(IllegalStateException::class.java) { store().peek() }
        assertFalse(file.exists())
        assertThrows(IllegalStateException::class.java) { store().load(5) }
        file.writeText("invalid ownership database")
        assertThrows(Exception::class.java) { store().peek() }
        assertEquals("invalid ownership database", file.readText())
        assertThrows(Exception::class.java) { store().load(5) }
        assertTrue(file.exists())
        assertEquals("invalid ownership database", file.readText())
    }
}
