package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FirewallOperationReceiptTest {
    private fun receipt(errors: Map<String, String> = emptyMap()) = FirewallOperationReceipt(
        FirewallOperationKind.ENABLE, "SHIZUKU", false, errors, false, false, true, false, false)

    @Test fun exportContainsOnlyKnownCategoriesAndNoRawIdentifiers() {
        val report = receipt(mapOf("private.package.name" to
            "Error [SNAPSHOT_PERMISSION] token=TOPSECRET uid=12345 /data/local/tmp/private 192.168.0.4 [PRIVATE_CODE]"))
        val exported = report.diagnosticSummary()
        assertTrue(exported.contains("SNAPSHOT_PERMISSION"))
        for (privateText in listOf("private.package.name", "TOPSECRET", "12345", "/data/local", "192.168.0.4", "PRIVATE_CODE")) {
            assertFalse(exported.contains(privateText))
        }
    }

    @Test fun rowShapeCategoriesRemainRedacted() {
        val value = receipt(mapOf("private.app" to "Error uid=12345 [SNAPSHOT_MAP_FORMAT] [SNAPSHOT_MAP_ROW] [SNAPSHOT_ROW_UID_SYNTAX]")).diagnosticSummary()
        assertTrue(value.contains("SNAPSHOT_MAP_FORMAT"))
        assertTrue(value.contains("SNAPSHOT_MAP_ROW"))
        assertTrue(value.contains("SNAPSHOT_ROW_UID_SYNTAX"))
        assertFalse(value.contains("12345"))
        assertFalse(value.contains("private.app"))
    }

    @Test fun uidShapeCodesAreExportedWithoutRawRowContent() {
        val value = receipt(mapOf("private.app" to "Error [SNAPSHOT_ROW_UID_SYNTAX] [SNAPSHOT_UID_SHAPE_KEY] uid=12345 [PRIVATE_CODE]")).diagnosticSummary()
        assertTrue(value.contains("SNAPSHOT_UID_SHAPE_KEY"))
        assertTrue(value.contains("SNAPSHOT_ROW_UID_SYNTAX"))
        assertFalse(value.contains("12345"))
        assertFalse(value.contains("private.app"))
        assertFalse(value.contains("PRIVATE_CODE"))
    }

    @Test fun receiptUsesItsOwnErrors() {
        val first = receipt(mapOf("_chain3" to "Error [SNAPSHOT_MAP_MISSING]"))
        val next = receipt(mapOf("_backend" to "Error [SHIZUKU_BIND_TIMEOUT]"))
        assertTrue(first.diagnosticSummary().contains("SNAPSHOT_MAP_MISSING"))
        assertFalse(first.diagnosticSummary().contains("SHIZUKU_BIND_TIMEOUT"))
        assertTrue(next.diagnosticSummary().contains("SHIZUKU_BIND_TIMEOUT"))
    }

    @Test fun recoveryRefusesEveryProtectedOrUnknownState() {
        assertTrue(receipt().canRecover)
        val base = receipt()
        assertFalse(base.copy(manualEnabled = true).canRecover)
        assertFalse(base.copy(manualIntent = true).canRecover)
        assertFalse(base.copy(recoveryRecords = false).canRecover)
        assertFalse(base.copy(automaticProtection = true).canRecover)
        assertFalse(base.copy(watcherActive = true).canRecover)
        assertFalse(base.copy(backend = "VPN").canRecover)
        assertFalse(base.copy(backend = "UNKNOWN").canRecover)
        assertFalse(base.copy(success = true).canRecover)
    }

    @Test fun uncategorizedMessagesAreNotCopied() {
        val value = receipt(mapOf("private.app" to "private raw payload [ARBITRARY_SECRET]")).diagnosticSummary()
        assertTrue(value.contains("UNCLASSIFIED"))
        assertFalse(value.contains("private"))
        assertFalse(value.contains("ARBITRARY_SECRET"))
    }

    @Test fun chainStillPendingCannotBeReportedAsSuccess() {
        val value = receipt().copy(success = true, pendingChain = true).diagnosticSummary()
        assertTrue(value.contains("Result: PARTIAL"))
        assertTrue(value.contains("Chain reconciliation pending: true"))
        assertTrue(value.startsWith("Hail firewall diagnostic v2"))
    }

    @Test fun successfulDeltaDistinguishesItsOutcomeFromOutstandingPolicyFailures() {
        val value = receipt().copy(operation = FirewallOperationKind.DELTA, success = true,
            requestedCount = 20, verifiedCount = 1, pendingCount = 19, pendingBlockCount = 19,
            protection = FirewallProtectionState.PARTIAL,
            pendingDiagnostics = FirewallPendingDiagnostics(unclassifiedTargets = 19,
                pendingCategories = setOf("UNCLASSIFIED"))).diagnosticSummary()
        assertTrue(value.contains("Result: PARTIAL"))
        assertTrue(value.contains("Current operation result: SUCCESS"))
        assertTrue(value.contains("Error scope: CURRENT_OPERATION"))
        assertTrue(value.contains("Pending targets with unavailable failure reason: 19"))
        assertTrue(value.contains("Pending last-failure categories: UNCLASSIFIED"))
        assertTrue(value.contains("Error count: 0"))
    }

    @Test fun retainedFailureCategoriesAreSanitizedBeforeExport() {
        val value = receipt().copy(success = true,
            pendingDiagnostics = FirewallPendingDiagnostics(outstandingFailures = 1,
                outstandingCategories = setOf("UID_RULE_CONFLICT", "PRIVATE_TOKEN", "private.package"))).diagnosticSummary()
        assertTrue(value.contains("Result: PARTIAL"))
        assertTrue(value.contains("UID_RULE_CONFLICT"))
        assertFalse(value.contains("PRIVATE_TOKEN"))
        assertFalse(value.contains("private.package"))
    }
}
