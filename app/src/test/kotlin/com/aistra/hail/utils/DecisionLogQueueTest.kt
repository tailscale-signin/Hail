package com.aistra.hail.utils

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class DecisionLogQueueTest {
    @Test fun aFullQueueDropsEventsAndAcceptsAgainAfterTheWriterCatchesUp() {
        val queue = DecisionLogQueue(eventLimit = 2, payloadLimitBytes = 100)
        assertTrue(queue.acquire(30))
        assertTrue(queue.acquire(30))
        assertFalse(queue.acquire(1))
        assertEquals(1L, queue.stats().droppedEvents)
        assertEquals(2, queue.stats().peakPendingEvents)
        assertFalse(queue.release(30))
        assertTrue(queue.acquire(40))
        assertFalse(queue.release(30))
        assertTrue(queue.release(40))
        assertEquals(0, queue.stats().pendingEvents)
        assertEquals(0, queue.stats().pendingPayloadBytes)
    }

    @Test fun payloadBudgetRejectsLargeEventsBeforeRetainingThem() {
        val queue = DecisionLogQueue(eventLimit = 10, payloadLimitBytes = 100)
        assertTrue(queue.acquire(80))
        assertFalse(queue.acquire(21))
        assertFalse(queue.acquire(101))
        assertTrue(queue.acquire(20))
        assertEquals(100, queue.stats().peakPendingPayloadBytes)
        assertEquals(2L, queue.stats().droppedEvents)
        assertFalse(queue.release(80))
        assertTrue(queue.release(20))
    }

    @Test fun simultaneousProducersAndWriterReleasesRespectBothLimits() {
        val queue = DecisionLogQueue(eventLimit = 4, payloadLimitBytes = 30)
        val executor = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val producers = (1..8).map {
                executor.submit {
                    start.await()
                    repeat(1000) {
                        if (queue.acquire(10)) {
                            Thread.yield()
                            queue.release(10)
                        }
                    }
                }
            }
            start.countDown()
            producers.forEach { it.get(10, TimeUnit.SECONDS) }
            val stats = queue.stats()
            assertTrue(stats.peakPendingEvents <= 3)
            assertTrue(stats.peakPendingPayloadBytes <= 30)
            assertEquals(0, stats.pendingEvents)
            assertEquals(0, stats.pendingPayloadBytes)
        } finally { executor.shutdownNow() }
    }

    @Test fun verboseBurstsLeaveReservedCapacityForCompletedOperationSummaries() {
        val queue = DecisionLogQueue(eventLimit = 4, payloadLimitBytes = 100,
            reservedEvents = 1, reservedPayloadBytes = 20)
        repeat(3) { assertTrue(queue.acquire(25)) }
        assertFalse(queue.acquire(1))
        assertTrue(queue.acquire(20, priority = true))
        assertFalse(queue.acquire(1, priority = true))
        assertEquals(2L, queue.stats().droppedEvents)
        assertEquals(1L, queue.stats().droppedPriorityEvents)
        repeat(3) { assertFalse(queue.release(25)) }
        assertTrue(queue.release(20))
    }

    @Test fun byteReservationProtectsSummariesBeforeTheEventLimitIsReached() {
        val queue = DecisionLogQueue(eventLimit = 10, payloadLimitBytes = 100,
            reservedEvents = 1, reservedPayloadBytes = 20)
        assertTrue(queue.acquire(80))
        assertFalse(queue.acquire(1))
        assertTrue(queue.acquire(20, priority = true))
        assertEquals(100, queue.stats().peakPendingPayloadBytes)
        assertFalse(queue.release(80))
        assertTrue(queue.release(20))
    }
}
