package com.aistra.hail.utils

/** Nonblocking admission for event tasks; export/clear barriers never compete for these slots. */
internal class DecisionLogQueue(val eventLimit: Int, val payloadLimitBytes: Int,
                               val reservedEvents: Int = 0, val reservedPayloadBytes: Int = 0) {
    init {
        require(eventLimit > 0 && payloadLimitBytes > 0)
        require(reservedEvents in 0 until eventLimit && reservedPayloadBytes in 0 until payloadLimitBytes)
    }
    private var pendingEvents = 0
    private var pendingBytes = 0
    private var peakEvents = 0
    private var peakBytes = 0
    private var droppedEvents = 0L
    private var droppedPriorityEvents = 0L

    data class Stats(val pendingEvents: Int, val pendingPayloadBytes: Int, val peakPendingEvents: Int,
                     val peakPendingPayloadBytes: Int, val droppedEvents: Long, val droppedPriorityEvents: Long)

    @Synchronized fun acquire(payloadBytes: Int, priority: Boolean = false): Boolean {
        require(payloadBytes > 0)
        val availableEvents = eventLimit - if (priority) 0 else reservedEvents
        val availableBytes = payloadLimitBytes - if (priority) 0 else reservedPayloadBytes
        if (pendingEvents >= availableEvents || payloadBytes > availableBytes - pendingBytes) {
            droppedEvents++
            if (priority) droppedPriorityEvents++
            return false
        }
        pendingEvents++
        pendingBytes += payloadBytes
        peakEvents = maxOf(peakEvents, pendingEvents)
        peakBytes = maxOf(peakBytes, pendingBytes)
        return true
    }

    @Synchronized fun release(payloadBytes: Int): Boolean {
        check(pendingEvents > 0 && payloadBytes in 1..pendingBytes)
        pendingEvents--
        pendingBytes -= payloadBytes
        return pendingEvents == 0
    }

    @Synchronized fun stats() = Stats(pendingEvents, pendingBytes, peakEvents, peakBytes, droppedEvents, droppedPriorityEvents)
}
