package com.aistra.hail.app

import java.util.UUID

/** Caller-visible completion describes this request, never aggregate continuing protection. */
internal class ApiOperationReceipt(val id: String = UUID.randomUUID().toString()) {
    var status = "ACCEPTED"
        private set
    var changed = 0
        private set
    var failed = 0
        private set
    var workId: String? = null
        private set
    var launchOutcome: String? = null
        private set
    val successfulOrAccepted: Boolean get() = status in setOf("SUCCESS", "DISPATCHED", "RECOVERY_DISPATCHED", "QUEUED")
    fun changed(changed: Int, failures: Int) {
        this.changed += changed.coerceAtLeast(0)
        failed += failures.coerceAtLeast(0)
        status = if (failed > 0) "PARTIAL" else "SUCCESS"
    }
    fun queued(workId: String) { this.workId = workId; status = "QUEUED" }
    fun complete(value: String) { if (status == "ACCEPTED") status = value }
    /** Prerequisite changes and Activity dispatch are independent outcomes. Neither erases the other. */
    fun launch(value: String) {
        require(value in setOf("DISPATCHED", "RECOVERY_DISPATCHED", "RECOVERY_PENDING", "NOT_DISPATCHED", "DISPATCH_FAILED"))
        launchOutcome = value
        status = when {
            status == "CANCELLED_UNKNOWN" -> status
            failed > 0 && value in setOf("DISPATCHED", "RECOVERY_DISPATCHED") -> "PARTIAL"
            failed > 0 -> if (changed > 0) "PARTIAL" else "FAILED"
            value == "DISPATCH_FAILED" -> if (changed > 0) "PARTIAL" else "FAILED"
            value in setOf("NOT_DISPATCHED", "RECOVERY_PENDING") && changed > 0 -> "PARTIAL"
            else -> value
        }
    }
    fun failed() {
        // A propagated exception may describe a target failure already counted by changed().
        failed = maxOf(failed, 1)
        status = if (changed > 0 || launchOutcome in setOf("DISPATCHED", "RECOVERY_DISPATCHED")) "PARTIAL" else "FAILED"
    }
    fun interrupted() { status = "CANCELLED_UNKNOWN" }
}
