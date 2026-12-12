package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test

class DecisionLogFieldsTest {
    @Test fun callerDetailsCannotReplaceOperationIdentityOrElapsedTime() {
        val fields = arrayOf<Pair<String, Any?>>("elapsedMs" to 3L, "seq" to 999L,
            "session" to "replacement", "operation" to "replacement", "step" to "request",
            "time" to "replacement", "source" to "replacement", "action" to "replacement",
            "mode" to "replacement", "androidUser" to 99, "package" to "replacement",
            "batchDurationMs" to 3L, "nextLimit" to 64)
        assertEquals(mapOf<String, Any?>("batchDurationMs" to 3L, "nextLimit" to 64),
            DecisionLogFields.bounded(fields).toMap())
    }

    @Test fun aggregateStatusCannotBeReplacedByDuplicateCallerFields() {
        val fields = arrayOf<Pair<String, Any?>>("status" to "FAILED", "status" to "SUCCESS", "failed" to 170)
        assertEquals(mapOf("status" to "FAILED", "failed" to 170),
            DecisionLogFields.bounded(fields, summary = true).toMap())
    }

    @Test fun summaryFieldsAndTextHaveIndependentSmallBounds() {
        val fields = (1..100).map { "field$it" to "x".repeat(1000) }.toTypedArray()
        val summary = DecisionLogFields.bounded(fields, summary = true)
        assertEquals(24, summary.size)
        assertTrue(summary.all { (_, value) -> (value as String).length == 128 })
        val detailed = DecisionLogFields.bounded(fields)
        assertEquals(64, detailed.size)
        assertTrue(detailed.all { (_, value) -> (value as String).length == 600 })
    }

    @Test fun invalidNamesAndCaseVariantsCannotSpoofReservedMetadata() {
        assertTrue(DecisionLogFields.bounded(arrayOf("ELAPSEDMS" to 1, "SESSION" to "spoof", "" to 1)).isEmpty())
    }
}
