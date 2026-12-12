package com.aistra.hail.utils

/** Sequence coverage of the retained detail stream, independent of lifetime writer counters. */
internal class DecisionLogRetention {
    data class SessionRange(val session: String, val firstSequence: Long, var lastSequence: Long,
                            var retainedEvents: Int = 0, var sequenceGaps: Long = 0,
                            var outOfOrderEvents: Int = 0) {
        val missingPrefixEvents: Long get() = (firstSequence - 1).coerceAtLeast(0)
    }

    private val sessions = linkedMapOf<String, SessionRange>()
    var retainedEvents = 0
        private set

    fun observe(session: String, sequence: Long) {
        require(session.isNotEmpty() && sequence > 0)
        val range = sessions.getOrPut(session) { SessionRange(session, sequence, sequence) }
        if (range.retainedEvents > 0) {
            if (sequence <= range.lastSequence) range.outOfOrderEvents++
            else range.sequenceGaps += sequence - range.lastSequence - 1
        }
        range.lastSequence = maxOf(range.lastSequence, sequence)
        range.retainedEvents++
        retainedEvents++
    }

    fun ranges(): List<SessionRange> = sessions.values.map { it.copy() }
    fun prefixTruncated() = sessions.values.any { it.missingPrefixEvents > 0 }
}
