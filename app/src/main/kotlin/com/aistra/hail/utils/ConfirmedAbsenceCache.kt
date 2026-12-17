package com.aistra.hail.utils

/** Negative evidence only; callers must never cache a failed/unknown lookup as absence. */
internal class ConfirmedAbsenceCache(private val capacity: Int = 512, private val ttlMs: Long = 30_000) {
    data class Key(val packageName: String, val user: Int, val mode: String, val backendEpoch: Long)
    private val entries = LinkedHashMap<Key, Long>(16, 0.75f, true)
    @Synchronized fun remember(key: Key, now: Long) {
        entries[key] = now
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }
    @Synchronized fun contains(key: Key, now: Long): Boolean {
        val observed = entries[key] ?: return false
        if (now < observed || now - observed >= ttlMs) { entries.remove(key); return false }
        return true
    }
    @Synchronized fun invalidate(packages: Collection<String>? = null) {
        if (packages == null) entries.clear() else entries.keys.removeAll { it.packageName in packages }
    }
}
