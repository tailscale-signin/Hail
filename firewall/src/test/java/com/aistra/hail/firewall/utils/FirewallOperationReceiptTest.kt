package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FirewallOperationReceiptTest {
    @Test fun helperLivenessMayRetryWithinExistingBoundsButLinkageCannot() {
        for (code in listOf("SHIZUKU_HEALTH_TIMEOUT", "SHIZUKU_HEALTH_BUSY", "SHIZUKU_HEALTH_FAILED")) {
            assertTrue(FirewallRetryPolicy.mayRetry(listOf("[$code]")))
            assertEquals(setOf(code), FirewallFailureCategories.of(listOf("[$code]")))
        }
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("[SHIZUKU_API_LINKAGE] [UID_CAPABILITY_UNAVAILABLE]")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("[SHIZUKU_HEALTH_FAILED] [UID_CAPABILITY_UNAVAILABLE]")))
    }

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

    @Test fun protectedUidAndLegacyHelperFailuresHaveActionableRedactedCategories() {
        val legacyErrors = listOf(
            "Hail's own UID cannot be firewalled",
            "System UID is excluded from automatic whitelist blocking",
            "UID shares Hail or its Shizuku backend",
            "Can't set firewall rule for system app private.package with appId 999",
            "Error: java.lang.IllegalArgumentException: Unsupported system UID"
        )
        legacyErrors.forEach { error ->
            assertEquals(setOf("UID_NOT_BLOCKABLE"), FirewallFailureCategories.of(listOf(error)))
        }
        // Older freeze versions used this same message for both protected and unresolved UIDs.
        assertEquals(setOf("UNCLASSIFIED"), FirewallFailureCategories.of(listOf("This UID cannot be firewalled safely")))
        val value = receipt(mapOf(
            "private.package" to "Unsupported system UID uid=1234 [SHIZUKU_HELPER_UPGRADE_REQUIRED]",
            "private.protected" to "UID shares Hail [UID_NOT_BLOCKABLE]",
            "private.unresolved" to "Could not resolve firewall UID [UID_UNRESOLVED]"
        )).diagnosticSummary()
        assertTrue(value.contains("SHIZUKU_HELPER_UPGRADE_REQUIRED"))
        assertTrue(value.contains("UID_NOT_BLOCKABLE"))
        assertTrue(value.contains("UID_UNRESOLVED"))
        assertFalse(value.contains("UNCLASSIFIED"))
        assertFalse(value.contains("private."))
        assertFalse(value.contains("1234"))
    }

    @Test fun unverifiedSystemUidGroupRemainsTransientRatherThanProtected() {
        val error = "System UID package group could not be verified"
        assertEquals(setOf("PACKAGE_STATE_UNAVAILABLE"), FirewallFailureCategories.of(listOf(error)))
        assertTrue(FirewallRetryPolicy.mayRetry(listOf(error)))
        assertEquals(setOf("UID_UNRESOLVED"), FirewallFailureCategories.of(listOf("unresolved-uid")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("This UID cannot be firewalled safely [UID_NOT_BLOCKABLE]")))
        assertFalse(FirewallRetryPolicy.mayRetry(listOf("Unsupported system UID [SHIZUKU_HELPER_UPGRADE_REQUIRED]")))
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

    @Test fun watcherReceiptSeparatesQuietObservationFromFallbackHealthWithoutIdentifiers() {
        val value = receipt().copy(watcherActive = true, watcherRestarts = 36, watcherSampleAgeMs = 6849,
            watcherObservationOnly = true, watcherStatus = "EVENT_OBSERVER_IDLE",
            skippedNotInstalled = setOf("private.removed.app")).diagnosticSummary()
        assertTrue(value.contains("Foreground watcher observation only: true"))
        assertTrue(value.contains("Foreground watcher health: EVENT_OBSERVER_IDLE"))
        assertTrue(value.contains("CURRENT_PROCESS_START_ATTEMPTS_AFTER_FIRST"))
        assertTrue(value.contains("Absent unowned app targets skipped: 1"))
        assertFalse(value.contains("private.removed.app"))
        assertFalse(receipt().copy(watcherStatus = "private.foreground.app").diagnosticSummary().contains("private.foreground.app"))
    }

    @Test fun plannedStartsAreNotLabeledAsCrashesAndOnlyKnownCounterNamesAreExported() {
        val value = receipt().copy(watcherRestarts = 23,
            watcherLifecycleCounts = mapOf("plannedStarts" to 24, "failedStarts" to 0,
                "private.account.identifier" to 999)).diagnosticSummary()
        assertTrue(value.contains("Foreground watcher start attempts after first: 23"))
        assertTrue(value.contains("Foreground watcher plannedStarts: 24"))
        assertTrue(value.contains("Foreground watcher failedStarts: 0"))
        assertFalse(value.contains("Foreground watcher restarts:"))
        assertFalse(value.contains("private.account.identifier"))
    }
}
