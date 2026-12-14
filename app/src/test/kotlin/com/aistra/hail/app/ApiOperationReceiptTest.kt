package com.aistra.hail.app

import org.junit.Assert.*
import org.junit.Test

class ApiOperationReceiptTest {
    @Test fun queueAcceptanceCannotBePromotedToCompletion() {
        val receipt = ApiOperationReceipt("operation")
        receipt.queued("worker")
        receipt.complete("SUCCESS")
        assertEquals("QUEUED", receipt.status)
        assertEquals("worker", receipt.workId)
    }
    @Test fun cancellationAfterWritesDoesNotClaimRollback() {
        val receipt = ApiOperationReceipt()
        receipt.changed(3, 0)
        receipt.interrupted()
        assertEquals("CANCELLED_UNKNOWN", receipt.status)
        assertEquals(3, receipt.changed)
    }
    @Test fun laterSuccessDoesNotEraseEarlierFailures() {
        val receipt = ApiOperationReceipt()
        receipt.changed(2, 1)
        receipt.changed(3, 0)
        receipt.complete("SUCCESS")
        assertEquals("PARTIAL", receipt.status)
        assertEquals(5, receipt.changed)
    }
}
