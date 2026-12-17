package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test

class OperationFailureEvidenceTest {
    @Test fun duplicatesDoNotConsumeTheFailureBudget() {
        val evidence = OperationFailureEvidence(2)
        repeat(20) { evidence.record("one.app", "UNSUPPORTED", "System UID") }
        evidence.record("two.app", "READBACK", "Unavailable")
        evidence.record("three.app", "READBACK", "Unavailable")
        val (failures, omitted) = evidence.snapshot()
        assertEquals(listOf("one.app", "two.app"), failures.map { it.packageName })
        assertEquals(1, omitted)
    }

    @Test fun retainedEvidenceIsBoundedAndSnapshotDoesNotMutate() {
        val evidence = OperationFailureEvidence(1)
        evidence.record("p".repeat(1000), "c".repeat(1000), "r".repeat(1000))
        val before = evidence.snapshot()
        evidence.record(null, "OTHER", null)
        assertEquals(256, before.first.single().packageName!!.length)
        assertEquals(80, before.first.single().category.length)
        assertEquals(240, before.first.single().reason.length)
        assertEquals(0, before.second)
        assertEquals(1, evidence.snapshot().second)
    }
}
