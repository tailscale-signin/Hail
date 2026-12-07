package com.aistra.hail.app

/** Only explicit Android refusals suppress repeated automation. Manual actions still reach Android.
 * Entries expire and are invalidated on package/backend changes; no permission or role is modified.
 */
internal class AutomaticFreezeRestrictions {
    private data class Key(val packageName: String, val mode: String)
    private data class Entry(val reason: String, val recordedAt: Long)
    private val entries = linkedMapOf<Key, Entry>()

    @Synchronized fun record(packageName: String, mode: String, cause: Throwable, now: Long) {
        val message = cause.message.orEmpty()
        val reason = when {
            cause is SecurityException && message.contains("Shell cannot change component state") ->
                "Android explicitly refused shell disable"
            cause is IllegalArgumentException && message.contains("can't be disabled", ignoreCase = true) ->
                "Android explicitly forbids disabling this package"
            else -> return
        }
        if (entries.size >= MAX_ENTRIES && Key(packageName, mode) !in entries) entries.remove(entries.keys.first())
        entries[Key(packageName, mode)] = Entry(reason, now)
    }

    @Synchronized fun reason(packageName: String, mode: String, now: Long): String? {
        val key = Key(packageName, mode)
        val entry = entries[key] ?: return null
        if (now < entry.recordedAt || now - entry.recordedAt >= MAX_AGE_MS) {
            entries.remove(key)
            return null
        }
        return entry.reason
    }

    @Synchronized fun invalidate(packageName: String) { entries.keys.removeAll { it.packageName == packageName } }
    @Synchronized fun clear() { entries.clear() }

    companion object {
        const val MAX_AGE_MS = 15 * 60 * 1000L
        private const val MAX_ENTRIES = 512
    }
}
