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
    fun changed(changed: Int, failures: Int) {
        this.changed += changed
        failed += failures
        status = if (failed > 0) "PARTIAL" else "SUCCESS"
    }
    fun queued(workId: String) { this.workId = workId; status = "QUEUED" }
    fun complete(value: String) { if (status == "ACCEPTED") status = value }
    fun failed() { status = if (changed > 0) "PARTIAL" else "FAILED" }
    fun interrupted() { status = "CANCELLED_UNKNOWN" }
}
