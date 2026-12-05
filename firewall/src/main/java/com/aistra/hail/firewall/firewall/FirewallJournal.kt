package com.aistra.hail.firewall.firewall

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Synchronous row transactions preserve pending-before-mutation ordering without rewriting every UID. */
internal class FirewallJournal(context: Context) {
    private val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private val store = Stores.get(context)
    private var saved = store.load(boot)
    var chainOwned = saved.chainOwned
    val records = saved.records.toMutableMap()

    fun save() { saved = store.save(saved, chainOwned, records) }

    companion object {
        /** Inspect saved evidence without migration, creation, or a new-boot reset. */
        fun peek(context: Context): FirewallJournalStore.State? = Stores.get(context).peek()
    }

    private object Stores {
        private val stores = mutableMapOf<String, FirewallJournalStore>()
        @Synchronized fun get(context: Context): FirewallJournalStore {
            val app = context.applicationContext
            val file = File(app.noBackupFilesDir, "firewall-ownership-v2.db")
            return stores.getOrPut(file.absolutePath) {
                val prefs = app.getSharedPreferences("hail_firewall_ownership", Context.MODE_PRIVATE)
                FirewallJournalStore(file,
                    migrated = { prefs.getBoolean("migrated_v2", false) },
                    legacy = { prefs.getString("journal", null) },
                    finishMigration = {
                        check(prefs.edit().remove("journal").putBoolean("migrated_v2", true).commit()) {
                            "Could not finish firewall journal migration"
                        }
                    })
            }
        }
    }
}

/** No default corruption handler: Android must never delete an unreadable ownership database. */
internal class FirewallJournalStore(
    private val file: File,
    private val migrated: () -> Boolean,
    private val legacy: () -> String?,
    private val finishMigration: () -> Unit
) : AutoCloseable {
    internal data class State(val boot: Int, val revision: Long, val chainOwned: Boolean,
        val records: Map<Pair<Int, Int>, FirewallOwnership.Record>)
    private var database: SQLiteDatabase? = null
    private var cached: State? = null

    /** This path must not call load/open: both may change recovery evidence. */
    @Synchronized fun peek(): State? {
        if (!file.isFile) {
            check(!file.exists() && !migrated()) { "Saved firewall ownership database is unavailable" }
            val raw = legacy() ?: return null
            val savedBoot = JSONObject(raw).getInt("boot")
            val parsed = FirewallJournalCodec.legacy(raw, savedBoot)
            return State(savedBoot, 0, parsed.chainOwned, parsed.records)
        }
        return SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY,
            DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("Firewall ownership database is corrupt; it was preserved") }).use { db ->
            check(db.version == 1) { "Saved firewall ownership schema is unavailable" }
            val before = metadata(db)
            val snapshot = readRecords(db, before)
            check(metadata(db) == before) { "Saved firewall ownership changed while it was inspected" }
            snapshot
        }
    }

    @Synchronized fun load(boot: Int): State {
        check(boot >= 0) { "Cannot identify this boot; firewall ownership is unavailable" }
        val db = database ?: open(boot).also { database = it }
        check(file.isFile) { "Firewall ownership database disappeared; recovery is required" }
        var metadata = metadata(db)
        if (metadata.boot != boot) {
            transaction(db) {
                db.delete("rules", null, null)
                db.execSQL("UPDATE metadata SET boot=?, revision=revision+1, chain_owned=0 WHERE id=1", arrayOf(boot))
            }
            metadata = metadata(db)
            cached = null
        }
        cached?.takeIf { it.boot == metadata.boot && it.revision == metadata.revision }?.let { return it }
        return readRecords(db, metadata).also { cached = it }
    }

    private fun readRecords(db: SQLiteDatabase, metadata: State): State {
        val records = linkedMapOf<Pair<Int, Int>, FirewallOwnership.Record>()
        db.rawQuery("SELECT uid,chain,baseline,last_rule,pending,leased,packages FROM rules", null).use { cursor ->
            while (cursor.moveToNext()) {
                val key = cursor.getInt(0) to cursor.getInt(1)
                val record = FirewallOwnership.Record(cursor.getInt(2), cursor.getInt(3),
                    if (cursor.isNull(4)) null else cursor.getInt(4), cursor.getInt(5) != 0,
                    FirewallJournalCodec.keys(JSONArray(cursor.getString(6))))
                FirewallJournalCodec.validate(key, record)
                check(records.put(key, record) == null) { "Duplicate firewall ownership row" }
            }
        }
        return metadata.copy(records = records.toMap())
    }

    @Synchronized fun save(previous: State, chainOwned: Boolean,
        records: Map<Pair<Int, Int>, FirewallOwnership.Record>): State {
        val db = checkNotNull(database) { "Journal must be loaded before it is saved" }
        check(file.isFile) { "Firewall ownership database disappeared; recovery is required" }
        records.forEach { (target, record) -> FirewallJournalCodec.validate(target, record) }
        val changed = records.filter { (target, value) -> previous.records[target] != value }
        val removed = previous.records.keys - records.keys
        if (changed.isEmpty() && removed.isEmpty() && previous.chainOwned == chainOwned) {
            val current = metadata(db)
            check(current.boot == previous.boot && current.revision == previous.revision) { "Firewall ownership changed; reload before retrying" }
            return previous
        }
        val next = State(previous.boot, previous.revision + 1, chainOwned, records.toMap())
        transaction(db) {
            val current = metadata(db)
            check(current.boot == previous.boot && current.revision == previous.revision) {
                "Firewall ownership changed while an operation was pending; reload before retrying"
            }
            for (target in removed) db.delete("rules", "uid=? AND chain=?", arrayOf(target.first.toString(), target.second.toString()))
            changed.forEach { (target, record) -> writeRow(db, target, record) }
            db.execSQL("UPDATE metadata SET revision=?, chain_owned=? WHERE id=1",
                arrayOf(next.revision, if (chainOwned) 1 else 0))
        }
        cached = next
        return next
    }

    private fun open(boot: Int): SQLiteDatabase {
        check(!migrated() || file.isFile) { "Migrated firewall ownership database is missing; recovery is required" }
        check(file.parentFile?.isDirectory == true || file.parentFile?.mkdirs() == true) { "Could not create firewall journal directory" }
        val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.CREATE_IF_NECESSARY,
            DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("Firewall ownership database is corrupt; it was preserved") })
        try {
            db.enableWriteAheadLogging()
            db.execSQL("PRAGMA synchronous=FULL")
            check(db.version in 0..1) { "Unsupported firewall journal schema" }
            if (db.version == 0) {
                check(!migrated()) { "Migrated firewall ownership schema is missing" }
                // Parse fully before importing; malformed legacy state never means an empty journal.
                val imported = FirewallJournalCodec.legacy(legacy(), boot)
                transaction(db) {
                    db.execSQL("CREATE TABLE metadata (id INTEGER PRIMARY KEY CHECK(id=1), boot INTEGER NOT NULL, " +
                        "revision INTEGER NOT NULL, chain_owned INTEGER NOT NULL CHECK(chain_owned IN (0,1)))")
                    db.execSQL("CREATE TABLE rules (uid INTEGER NOT NULL CHECK(uid>=0), chain INTEGER NOT NULL CHECK(chain IN (9,12)), " +
                        "baseline INTEGER NOT NULL CHECK(baseline IN (0,2)), last_rule INTEGER NOT NULL CHECK(last_rule IN (0,2)), " +
                        "pending INTEGER CHECK(pending IN (0,2)), leased INTEGER NOT NULL CHECK(leased IN (0,1)), " +
                        "packages TEXT NOT NULL, PRIMARY KEY(uid,chain))")
                    db.execSQL("INSERT INTO metadata(id,boot,revision,chain_owned) VALUES(1,?,0,?)",
                        arrayOf(boot, if (imported.chainOwned) 1 else 0))
                    imported.records.forEach { (target, record) -> writeRow(db, target, record) }
                    db.version = 1
                }
            }
            metadata(db)
            if (!migrated()) finishMigration()
            return db
        } catch (failure: Exception) {
            db.close()
            throw failure
        }
    }

    private fun metadata(db: SQLiteDatabase): State = db.rawQuery("SELECT boot,revision,chain_owned FROM metadata WHERE id=1", null).use {
        check(it.moveToFirst()) { "Firewall ownership metadata is missing" }
        val boot = it.getInt(0)
        val revision = it.getLong(1)
        val chain = it.getInt(2)
        check(boot >= 0 && revision >= 0 && chain in 0..1 && !it.moveToNext()) { "Invalid firewall ownership metadata" }
        State(boot, revision, chain != 0, emptyMap())
    }

    private fun writeRow(db: SQLiteDatabase, target: Pair<Int, Int>, record: FirewallOwnership.Record) {
        val values = ContentValues().apply {
            put("uid", target.first); put("chain", target.second)
            put("baseline", record.baseline); put("last_rule", record.last)
            if (record.pending == null) putNull("pending") else put("pending", record.pending)
            put("leased", if (record.leased) 1 else 0)
            put("packages", JSONArray(record.keys.sorted()).toString())
        }
        check(db.insertWithOnConflict("rules", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
            "Could not persist firewall ownership row"
        }
    }

    private inline fun <T> transaction(db: SQLiteDatabase, action: () -> T): T {
        db.beginTransaction()
        try {
            val result = action()
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }

    @Synchronized override fun close() {
        database?.close()
        database = null
        cached = null
    }
}
