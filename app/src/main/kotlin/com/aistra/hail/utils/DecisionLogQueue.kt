package com.aistra.hail.utils

/** Nonblocking admission for event tasks; export/clear barriers never compete for these slots. */
internal class DecisionLogQueue(val eventLimit: Int, val payloadLimitBytes: Int) {
    private var pendingEvents = 0
    private var pendingBytes = 0
    private var peakEvents = 0
    private var peakBytes = 0
    private var droppedEvents = 0L

    data class Stats(val pendingEvents: Int, val pendingPayloadBytes: Int, val peakPendingEvents: Int,
                     val peakPendingPayloadBytes: Int, val droppedEvents: Long)

    @Synchronized fun acquire(payloadBytes: Int): Boolean {
        require(payloadBytes > 0)
        if (pendingEvents >= eventLimit || payloadBytes > payloadLimitBytes - pendingBytes) {
            droppedEvents++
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

    @Synchronized fun stats() = Stats(pendingEvents, pendingBytes, peakEvents, peakBytes, droppedEvents)
}
