package com.aistra.hail.firewall.utils

/**
 * Process-local negative eligibility evidence. It never owns a rule or deletes
 * durable acquisition intent. Only a typed unsupported refusal earns backoff.
 */
internal class AutomaticUnsupportedBackoff(
    private val intervalMs: Long = 5 * 60_000L,
    private val capacity: Int = 1024
) {
    private val refusedAt = LinkedHashMap<String, Long>()

    init {
        require(intervalMs > 0 && capacity > 0)
    }

    @Synchronized fun record(examined: Set<String>, refused: Set<String>, now: Long) {
        for (key in examined) {
            refusedAt.remove(key)
            if (key in refused) {
                if (refusedAt.size >= capacity) refusedAt.remove(refusedAt.keys.first())
                refusedAt[key] = now
            }
        }
    }

    @Synchronized fun deferred(candidates: Set<String>, explicit: Set<String>, now: Long): Set<String> {
        refusedAt.entries.removeAll { (_, at) -> now < at || now - at >= intervalMs }
        return candidates.filterTo(linkedSetOf()) { it !in explicit && refusedAt.containsKey(it) }
    }

    @Synchronized fun invalidate(matches: (String) -> Boolean) {
        refusedAt.keys.removeAll(matches)
    }

    @Synchronized fun clear() { refusedAt.clear() }
}
