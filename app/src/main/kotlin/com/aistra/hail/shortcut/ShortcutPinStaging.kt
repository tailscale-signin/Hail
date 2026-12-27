package com.aistra.hail.shortcut

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.Build
import android.os.BaseBundle
import android.os.Bundle
import android.os.PersistableBundle
import android.util.AtomicFile
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.aistra.hail.utils.HLog
import com.aistra.hail.utils.HShortcuts
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

/**
 * Pending URI icons are not decoded by LauncherApps. Publish one temporary dynamic record first,
 * so both the approval preview and a launcher's delayed install queue receive stored-icon flags.
 * All publisher mutations share this monitor; recovery never runs just because a provider starts.
 */
internal object ShortcutPinStaging {
    const val JOURNAL_NAME = "shortcut-pin-staging-v1.json"
    const val DEFERRED_NAME = "shortcut-dynamic-commands-v1.json"
    private const val MAX_JOURNAL_BYTES = 256 * 1024
    @Volatile private var generation = 0L

    fun recoveryVersion(): Long = generation

    @Synchronized
    fun pendingShortcutId(context: Context): String? = read(context)?.id

    @Synchronized
    fun requestPin(context: Context, shortcut: ShortcutInfoCompat, callback: IntentSender?,
                   batchRequestId: String? = null): Boolean {
        fun stillRequested() = batchRequestId == null ||
            ShortcutBatchController.mayDispatch(batchRequestId, shortcut.id)
        if (!stillRequested()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ShortcutManagerCompat.requestPinShortcut(context, shortcut, callback)
        }
        var prepared: Journal? = null
        var relay: PendingIntent? = null
        return try {
            if (!reconcile(context) || read(context) != null) return false
            val manager = manager(context)
            val existing = manager.getShortcuts(ShortcutManager.FLAG_MATCH_DYNAMIC or
                ShortcutManager.FLAG_MATCH_PINNED or ShortcutManager.FLAG_MATCH_MANIFEST or
                ShortcutManager.FLAG_MATCH_CACHED).any { it.id == shortcut.id }
            if (shortcut.icon?.type != IconCompat.TYPE_URI || existing) {
                return stillRequested() && ShortcutManagerCompat.requestPinShortcut(context, shortcut, callback)
            }
            require(shortcut.id.isNotEmpty() && shortcut.id.length <= 1024)

            val activity = shortcut.activity ?: context.packageManager
                .getLaunchIntentForPackage(context.packageName)?.component
                ?: throw IOException("No launcher activity for the temporary shortcut")
            require(activity.packageName == context.packageName)
            val dynamics = manager.dynamicShortcuts.filter { it.activity == activity }
            val manifests = manager.manifestShortcuts.count { it.activity == activity }
            val capacity = manager.maxShortcutCountPerActivity - manifests
            require(capacity > 0 && dynamics.size <= capacity) { "No dynamic shortcut capacity" }
            val victim = if (dynamics.size == capacity) {
                dynamics.sortedWith(compareByDescending<ShortcutInfo> { it.rank }.thenBy { it.id })
                    .firstNotNullOfOrNull { pin ->
                        HShortcuts.restorableDynamicIcon(pin)?.takeIf { it.type == IconCompat.TYPE_URI }
                            ?.let { icon -> Snapshot.create(context, pin, icon) }
                    } ?: throw IOException("No safely restorable Hail shortcut can reserve a slot")
            } else null
            val rank = victim?.rank ?: ((dynamics.maxOfOrNull { it.rank } ?: -1) + 1)
            val staged = ShortcutInfoCompat.Builder(shortcut).setActivity(activity).setRank(rank).build()
            prepared = Journal(UUID.randomUUID().toString(), shortcut.id, batchRequestId, victim)
            write(context, prepared)
            generation++
            if (victim != null) manager.removeDynamicShortcuts(listOf(victim.id))
            check(manager.addDynamicShortcuts(listOf(staged.toShortcutInfo()))) {
                "Temporary shortcut publication was rate limited"
            }
            check(manager.dynamicShortcuts.any { it.id == shortcut.id && it.activity == activity }) {
                "Temporary shortcut was not published"
            }
            relay = relay(context, prepared, callback)
            val accepted = stillRequested() && ShortcutManagerCompat.requestPinShortcut(context, shortcut, relay.intentSender)
            if (!accepted) {
                relay.cancel()
                restore(context, prepared)
            }
            accepted
        } catch (cancelled: CancellationException) {
            relay?.cancel()
            prepared?.let { recoverAfterFailure(context, it) }
            throw cancelled
        } catch (error: Exception) {
            HLog.e(error)
            relay?.cancel()
            prepared?.let { recoverAfterFailure(context, it) }
            false
        }
    }

    /** Pinned records are always safe to reconcile; an unapproved prompt remains untouched. */
    @Synchronized
    fun reconcile(context: Context, allowUnpinned: Boolean = false,
                  expectedVersion: Long? = null): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        return try {
            val journal = read(context) ?: return drainDeferred(context)
            val pinned = manager(context).pinnedShortcuts.any { it.id == journal.id }
            if (!pinned && (!allowUnpinned || (expectedVersion != null && expectedVersion != generation))) {
                return false
            }
            restore(context, journal)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            HLog.e(error)
            false
        }
    }

    /** An old Activity resume must not undo the next batch item already dispatched on another thread. */
    @Synchronized
    fun reconcileAfterResume(context: Context, observedVersion: Long): Boolean {
        val journal = read(context) ?: return drainDeferred(context)
        val batch = ShortcutBatchController.state.value
        val dismissed = journal.batchRequestId != null &&
            batch.awaiting?.let { it.requestId == journal.batchRequestId && it.confirmationDismissed } == true
        return reconcile(context, allowUnpinned = !batch.active || dismissed,
            expectedVersion = observedVersion)
    }

    /** A relay for an older request can never clean up a newer transaction. */
    @Synchronized
    fun accepted(context: Context, token: String, id: String) {
        val journal = read(context) ?: return
        if (journal.token != token || journal.id != id) return
        reconcile(context)
    }

    /** Explicit dismissal/retry/cancellation has a request ID even when Activity resume ran earlier. */
    @Synchronized
    fun reconcileBatchRequest(context: Context, requestId: String): Boolean {
        val journal = read(context) ?: return drainDeferred(context)
        if (journal.batchRequestId != requestId) return false
        return reconcile(context, allowUnpinned = true)
    }

    /** Background startup, recents, settings and repair must not evict a live approval record. */
    @Synchronized
    fun mutate(context: Context, mutation: () -> Boolean): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (!reconcile(context) || read(context) != null)) return false
        return mutation()
    }

    /** Settings/backup callers commit their preference independently, so retain their command first. */
    @Synchronized
    fun mutateDynamic(context: Context, kind: String, argument: String? = null): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return HShortcuts.applyDynamicCommand(kind, argument)
        }
        return try {
            val commands = readDeferred(context)
            commands.put(JSONObject().put("kind", kind).put("argument", argument))
            writeDeferred(context, commands)
            // A live approval keeps the command on disk. Both cleanup and foreground recovery
            // replay it; no caller has to remember to retry a setting after its preference changed.
            reconcile(context)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            HLog.e(error)
            false
        }
    }

    private fun restore(context: Context, journal: Journal): Boolean {
        if (read(context)?.token != journal.token) return false
        val manager = manager(context)
        // A verified pin survives this membership removal, including its persisted icon URI.
        manager.removeDynamicShortcuts(listOf(journal.id))
        check(manager.dynamicShortcuts.none { it.id == journal.id }) { "Temporary shortcut remains dynamic" }
        journal.victim?.let { victim ->
            val current = manager.dynamicShortcuts.firstOrNull { it.id == victim.id }
            if (current == null) {
                check(manager.addDynamicShortcuts(listOf(victim.toShortcut(context)))) {
                    "Restoring the reserved shortcut was rate limited"
                }
            } else {
                check(victim.matches(current)) { "Reserved shortcut changed during staging" }
            }
            check(manager.dynamicShortcuts.any { victim.matches(it) }) { "Reserved shortcut was not restored" }
        }
        file(context).delete()
        check(read(context) == null) { "Shortcut staging journal could not be cleared" }
        generation++
        return drainDeferred(context)
    }

    private fun recoverAfterFailure(context: Context, journal: Journal) {
        try { restore(context, journal) } catch (error: Exception) { HLog.e(error) }
    }

    private fun relay(context: Context, journal: Journal, callback: IntentSender?): PendingIntent {
        val intent = Intent(context, ShortcutPinResultReceiver::class.java)
            .setAction(ShortcutPinResultReceiver.ACTION)
            .setData(Uri.Builder().scheme(ShortcutPinResultReceiver.SCHEME).authority(journal.token)
                .appendPath(journal.id).build())
        if (callback != null) intent.putExtra(ShortcutPinResultReceiver.DELEGATE, callback)
        return PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun manager(context: Context) = requireNotNull(context.getSystemService(ShortcutManager::class.java))
    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, JOURNAL_NAME))

    private fun deferredFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, DEFERRED_NAME))

    private fun readDeferred(context: Context): JSONArray {
        val input = try { deferredFile(context).openRead() } catch (_: FileNotFoundException) { return JSONArray() }
        val bytes = input.use {
            require(it.channel.size() <= MAX_JOURNAL_BYTES)
            it.readBytes()
        }
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        require(json.getInt("schema") == 1)
        return json.getJSONArray("commands")
    }

    private fun writeDeferred(context: Context, commands: JSONArray) {
        val bytes = JSONObject().put("schema", 1).put("commands", commands).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_JOURNAL_BYTES)
        atomicWrite(deferredFile(context), bytes)
    }

    private fun drainDeferred(context: Context): Boolean {
        check(read(context) == null) { "Cannot replay dynamic mutations during staging" }
        var commands = readDeferred(context)
        while (commands.length() > 0) {
            val command = commands.getJSONObject(0)
            if (!HShortcuts.applyDynamicCommand(command.getString("kind"), command.optionalString("argument"))) return false
            // Each command is idempotent on its own IDs. A crash after applying it but before this
            // atomic write replays it safely instead of losing the remaining user operations.
            val remaining = JSONArray()
            for (index in 1 until commands.length()) remaining.put(commands.getJSONObject(index))
            writeDeferred(context, remaining)
            commands = remaining
        }
        deferredFile(context).delete()
        return true
    }

    private fun read(context: Context): Journal? {
        val input = try { file(context).openRead() } catch (_: FileNotFoundException) { return null }
        val bytes = input.use {
            require(it.channel.size() <= MAX_JOURNAL_BYTES) { "Shortcut staging journal is too large" }
            it.readBytes()
        }
        require(bytes.size <= MAX_JOURNAL_BYTES) { "Shortcut staging journal is too large" }
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        require(json.getInt("schema") == 1)
        val token = json.getString("token")
        require(UUID.fromString(token).toString() == token)
        val id = json.getString("id")
        require(id.isNotEmpty() && id.length <= 1024)
        return Journal(token, id, json.optionalString("batchRequestId"),
            json.optJSONObject("victim")?.let { Snapshot(it) })
    }

    private fun write(context: Context, journal: Journal) {
        val json = JSONObject().put("schema", 1).put("token", journal.token).put("id", journal.id)
            .put("batchRequestId", journal.batchRequestId)
            .put("victim", journal.victim?.json)
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_JOURNAL_BYTES)
        atomicWrite(file(context), bytes)
    }

    private fun atomicWrite(atomic: AtomicFile, bytes: ByteArray) {
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
        check(atomic.openRead().use { it.readBytes() }.contentEquals(bytes)) { "Shortcut journal write did not complete" }
    }

    private data class Journal(val token: String, val id: String, val batchRequestId: String?, val victim: Snapshot?)

    private class Snapshot(val json: JSONObject) {
        val id: String get() = json.getString("id")
        val rank: Int get() = json.getInt("rank")

        fun toShortcut(context: Context): ShortcutInfo {
            val intent = Intent.parseUri(json.getString("intent"), Intent.URI_INTENT_SCHEME)
            json.optJSONObject("intentExtras")?.let { intent.replaceExtras(Bundle(decodeBundle(it))) }
            val builder = ShortcutInfo.Builder(context, id).setShortLabel(json.getString("label"))
                .setIntent(intent)
                .setRank(rank).setIcon(icon(context).toIcon(context))
            json.optionalString("activity")?.let { builder.setActivity(requireNotNull(ComponentName.unflattenFromString(it))) }
            json.optionalString("longLabel")?.let(builder::setLongLabel)
            json.optionalString("disabledMessage")?.let(builder::setDisabledMessage)
            builder.setCategories(json.getJSONArray("categories").strings().toSet())
            json.optJSONObject("extras")?.let { builder.setExtras(decodeBundle(it)) }
            json.optionalString("locusId")?.let { builder.setLocusId(android.content.LocusId(it)) }
            return builder.build()
        }

        private fun icon(context: Context): IconCompat {
            json.optionalString("iconUri")?.let {
                val uri = Uri.parse(it)
                require(uri.scheme == "content" && uri.authority == context.packageName + ShortcutIconStore.AUTHORITY_SUFFIX &&
                    uri.encodedPath?.matches(Regex("/icons/[0-9a-f]{64}\\.png")) == true &&
                    uri.query == null && uri.fragment == null)
                context.contentResolver.openFileDescriptor(uri, "r")?.use { } ?: throw IOException("Reserved shortcut icon is missing")
                return IconCompat.createWithContentUri(uri)
            }
            val name = json.getString("iconResource")
            require(name.startsWith(context.packageName + ":"))
            val resource = context.resources.getIdentifier(name, null, null)
            require(resource != 0)
            return IconCompat.createWithResource(context, resource)
        }

        fun matches(shortcut: ShortcutInfo): Boolean = metadata(shortcut).toString() ==
            JSONObject(json.toString()).apply { remove("iconUri"); remove("iconResource") }.toString()

        companion object {
            fun create(context: Context, shortcut: ShortcutInfo, icon: IconCompat): Snapshot? {
                if (!shortcut.isDynamic || shortcut.isImmutable || !shortcut.isEnabled || shortcut.intents?.size != 1) return null
                val json = metadata(shortcut)
                when (icon.type) {
                    IconCompat.TYPE_URI -> json.put("iconUri", icon.uri.toString())
                    IconCompat.TYPE_RESOURCE -> json.put("iconResource", context.resources.getResourceName(icon.resId))
                    else -> return null
                }
                return Snapshot(json).also { it.toShortcut(context) }
            }

            private fun metadata(shortcut: ShortcutInfo) = JSONObject().put("id", shortcut.id)
                .put("label", shortcut.shortLabel.toString()).put("longLabel", shortcut.longLabel?.toString())
                .put("disabledMessage", shortcut.disabledMessage?.toString()).put("rank", shortcut.rank)
                .put("intent", requireNotNull(shortcut.intent).toUri(Intent.URI_INTENT_SCHEME))
                .put("intentExtras", shortcut.intent?.extras?.let { encodeBundle(it) })
                .put("activity", shortcut.activity?.flattenToString())
                .put("categories", JSONArray(shortcut.categories.orEmpty().sorted()))
                .put("extras", shortcut.extras?.let { encodeBundle(it) })
                .put("locusId", shortcut.locusId?.id)
        }
    }

    // PersistableBundle has a small, closed value set. JSON keeps recovery independent of Parcel
    // layouts and binder objects across an app/OS update; long values are encoded as decimal text.
    @Suppress("DEPRECATION")
    private fun encodeBundle(bundle: BaseBundle, depth: Int = 0): JSONObject {
        require(depth <= 8)
        return JSONObject().apply {
            for (key in bundle.keySet().sorted()) {
                val value = bundle[key]
                val encoded = JSONObject()
                when (value) {
                    null -> encoded.put("type", "null")
                    is String -> encoded.put("type", "string").put("value", value)
                    is Boolean -> encoded.put("type", "boolean").put("value", value)
                    is Int -> encoded.put("type", "int").put("value", value)
                    is Long -> encoded.put("type", "long").put("value", value.toString())
                    is Double -> encoded.put("type", "double").put("value", value.toString())
                    is BooleanArray -> encoded.put("type", "booleans").put("value", JSONArray(value.toList()))
                    is IntArray -> encoded.put("type", "ints").put("value", JSONArray(value.toList()))
                    is LongArray -> encoded.put("type", "longs").put("value", JSONArray(value.map(Long::toString)))
                    is DoubleArray -> encoded.put("type", "doubles").put("value", JSONArray(value.map(Double::toString)))
                    is Array<*> -> {
                        require(value.all { it == null || it is String })
                        encoded.put("type", "strings").put("value", JSONArray(value.toList()))
                    }
                    is PersistableBundle -> encoded.put("type", "bundle").put("value", encodeBundle(value, depth + 1))
                    else -> error("Unsupported shortcut extras")
                }
                put(key, encoded)
            }
        }
    }

    private fun decodeBundle(json: JSONObject, depth: Int = 0): PersistableBundle {
        require(depth <= 8)
        return PersistableBundle().apply {
            for (key in json.keys()) {
                val entry = json.getJSONObject(key)
                val array = entry.optJSONArray("value")
                when (entry.getString("type")) {
                    "null" -> putString(key, null)
                    "string" -> putString(key, entry.getString("value"))
                    "boolean" -> putBoolean(key, entry.getBoolean("value"))
                    "int" -> putInt(key, entry.getInt("value"))
                    "long" -> putLong(key, entry.getString("value").toLong())
                    "double" -> putDouble(key, entry.getString("value").toDouble())
                    "booleans" -> putBooleanArray(key, BooleanArray(requireNotNull(array).length()) { array.getBoolean(it) })
                    "ints" -> putIntArray(key, IntArray(requireNotNull(array).length()) { array.getInt(it) })
                    "longs" -> putLongArray(key, LongArray(requireNotNull(array).length()) { array.getString(it).toLong() })
                    "doubles" -> putDoubleArray(key, DoubleArray(requireNotNull(array).length()) { array.getString(it).toDouble() })
                    "strings" -> putStringArray(key, Array(requireNotNull(array).length()) { if (array.isNull(it)) null else array.getString(it) })
                    "bundle" -> putPersistableBundle(key, decodeBundle(entry.getJSONObject("value"), depth + 1))
                    else -> error("Unsupported shortcut extras format")
                }
            }
        }
    }

    private fun JSONObject.optionalString(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null
    private fun JSONArray.strings() = List(length()) { getString(it) }
}
