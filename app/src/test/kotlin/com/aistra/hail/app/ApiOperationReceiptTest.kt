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

    @Test fun successfulThawDoesNotHideActualLaunchDispatch() {
        val receipt = ApiOperationReceipt()
        receipt.changed(1, 0)
        receipt.launch("DISPATCHED")
        receipt.complete("SUCCESS")
        assertEquals("DISPATCHED", receipt.status)
        assertEquals("DISPATCHED", receipt.launchOutcome)
        assertEquals(1, receipt.changed)
        assertTrue(receipt.successfulOrAccepted)
    }

    @Test fun launchedAppKeepsPrerequisitePartialFailuresVisible() {
        val receipt = ApiOperationReceipt()
        receipt.changed(2, 1)
        receipt.launch("DISPATCHED")
        receipt.complete("SUCCESS")
        assertEquals("PARTIAL", receipt.status)
        assertEquals("DISPATCHED", receipt.launchOutcome)
        assertEquals(1, receipt.failed)
        assertFalse(receipt.successfulOrAccepted)
    }

    @Test fun failedDispatchDoesNotEraseCompletedThawOrCountAnExceptionTwice() {
        val receipt = ApiOperationReceipt()
        receipt.changed(1, 1)
        receipt.launch("DISPATCH_FAILED")
        receipt.failed()
        assertEquals("PARTIAL", receipt.status)
        assertEquals("DISPATCH_FAILED", receipt.launchOutcome)
        assertEquals(1, receipt.changed)
        assertEquals(1, receipt.failed)
    }

    @Test fun pendingRecoveryIsDifferentFromDispatchingRecoveryUi() {
        val pending = ApiOperationReceipt().apply { launch("RECOVERY_PENDING"); complete("SUCCESS") }
        val dispatched = ApiOperationReceipt().apply { launch("RECOVERY_DISPATCHED"); complete("SUCCESS") }
        assertEquals("RECOVERY_PENDING", pending.status)
        assertFalse(pending.successfulOrAccepted)
        assertEquals("RECOVERY_DISPATCHED", dispatched.status)
        assertTrue(dispatched.successfulOrAccepted)
    }

    @Test fun preparationFailureNeverClaimsACompletedLaunch() {
        val receipt = ApiOperationReceipt()
        receipt.launch("NOT_DISPATCHED")
        receipt.failed()
        receipt.complete("SUCCESS")
        assertEquals("FAILED", receipt.status)
        assertEquals("NOT_DISPATCHED", receipt.launchOutcome)
        assertEquals(1, receipt.failed)
    }
}
