package com.aistra.hail.firewall.privacy

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiagnosticRedactorTest {
    @Test fun protectionAndRegistrationScopesRemainExplicitButFreeTextDoesNot() {
        val input = """{"evidenceScope":"SAVED_STATE_WITH_CURRENT_BOOT_READBACK_MARKERS","scopeNames":["ALL_COVERED_NETWORKS","METERED_NETWORKS","private name"],"countUnits":"PACKAGE_OWNER_KEYS_UIDS_AND_CHAIN_RULES_ARE_DISTINCT","registrationPhase":"RETIREMENT_FAILED","typedExclusions":["CAPABILITY_UNAVAILABLE","private exclusion"]}"""
        val output = JSONObject(DiagnosticRedactor("export").redactLine(input))
        assertEquals("SAVED_STATE_WITH_CURRENT_BOOT_READBACK_MARKERS", output.getString("evidenceScope"))
        assertEquals("METERED_NETWORKS", output.getJSONArray("scopeNames").getString(1))
        assertEquals("[text removed]", output.getJSONArray("scopeNames").getString(2))
        assertEquals("PACKAGE_OWNER_KEYS_UIDS_AND_CHAIN_RULES_ARE_DISTINCT", output.getString("countUnits"))
        assertEquals("RETIREMENT_FAILED", output.getString("registrationPhase"))
        assertEquals("CAPABILITY_UNAVAILABLE", output.getJSONArray("typedExclusions").getString(0))
        assertEquals("[text removed]", output.getJSONArray("typedExclusions").getString(1))
    }

    @Test fun watcherLifecycleAndManagerVersionRemainSeparateWithoutExposingPackageIdentity() {
        val input = """{"helper":{"managerPackage":"moe.shizuku.privileged.api","managerVersionName":"13.6.0.r1086.2650830c","serviceApi":13,"observedProtocol":4714,"managerVersionSource":"INSTALLED_PACKAGE_METADATA","functionalHealth":{"status":"RESPONSIVE","scope":"HELPER_TRANSACTION_ONLY"}},"watcher":{"counterScope":"CURRENT_PROCESS","visibilityScope":"FOCUSED_TASK_ONLY","lastStartReason":"OBSERVE_EVENTS","plannedStarts":24,"failedStarts":0}}"""
        val output = DiagnosticRedactor("export").redactLine(input)
        assertFalse(output.contains("moe.shizuku.privileged.api"))
        val parsed = JSONObject(output)
        assertEquals("13.6.0.r1086.2650830c", parsed.getJSONObject("helper").getString("managerVersionName"))
        assertEquals(13, parsed.getJSONObject("helper").getInt("serviceApi"))
        assertEquals("HELPER_TRANSACTION_ONLY", parsed.getJSONObject("helper").getJSONObject("functionalHealth").getString("scope"))
        assertEquals("CURRENT_PROCESS", parsed.getJSONObject("watcher").getString("counterScope"))
        assertEquals("FOCUSED_TASK_ONLY", parsed.getJSONObject("watcher").getString("visibilityScope"))
        assertEquals(0, parsed.getJSONObject("watcher").getInt("failedStarts"))
    }

    @Test fun identifiersInKeysArraysAndMessagesAreRedactedWithStableLocalPseudonyms() {
        val input = """{"time":"2026-12-06T01:20:30Z","package":"com.example.secret","uid":12345,"elapsedMs":15,"nested":{"com.example.secret":{"error":"com.example.secret failed"}},"keys":["com.example.secret"]}"""
        val result = DiagnosticRedactor("one-export").redactLine(input)
        assertFalse(result.contains("com.example.secret")); assertFalse(result.contains("2026-12-06"))
        val parsed = JSONObject(result)
        assertFalse(parsed.has("uid")); assertEquals(15, parsed.getInt("elapsedMs"))
        val pseudonym = parsed.getString("package")
        assertEquals(pseudonym, parsed.getJSONArray("keys").getString(0))
        assertTrue(parsed.getJSONObject("nested").has(pseudonym))
        assertNotEquals(result, DiagnosticRedactor("another-export").redactLine(input))
    }
    @Test fun malformedRecordsNeverFallBackToRawSensitiveData() {
        val result = DiagnosticRedactor("salt").redactLine("com.example.secret incomplete {")
        assertFalse(result.contains("com.example.secret"))
        assertTrue(JSONObject(result).getBoolean("unparseableRecord"))
    }
    @Test fun freeTextAndStableOperationIdsDoNotEscapeThroughDiagnosticPayloads() {
        val input = """{"error":"Account Alice at /data/local/private","reason":"token=supersecret","unknownField":"alice@example.net","session":"same-session","operation":"same-operation","step":"backend_failed","count":3,"success":false,"items":["Sensitive app title","com.example.secret"]}"""
        val first = DiagnosticRedactor("first").redactLine(input)
        for (secret in listOf("Alice", "/data/local/private", "supersecret", "alice@example.net", "same-session", "same-operation", "Sensitive app title", "com.example.secret"))
            assertFalse(secret, first.contains(secret))
        val parsed = JSONObject(first)
        assertEquals("backend_failed", parsed.getString("step"))
        assertEquals(3, parsed.getInt("count")); assertFalse(parsed.getBoolean("success"))
        assertNotEquals(parsed.getString("session"), JSONObject(DiagnosticRedactor("second").redactLine(input)).getString("session"))
        val exported = JSONObject(DiagnosticRedactor("export").redactLine(first))
        assertNotEquals(parsed.getJSONArray("items").getString(1), exported.getJSONArray("items").getString(1))
        assertEquals(3, exported.getInt("count"))
    }

    @Test fun exportRedactsNestedSummariesRecordedBeforePrivacyWasEnabled() {
        val summary = """{"session":"cleartext-session","operation":"cleartext-operation","package":"com.example.secret","time":"2026-12-12T00:01:02Z","error":"Private account Alice","step":"operation_complete","status":"PARTIAL","failed":170,"changed":0}"""
        val header = """{"completedOperations":{"retained":1,"records":[$summary]},"detailRetention":{"sessions":[{"session":"cleartext-session","firstSequence":10,"lastSequence":20}]}}"""
        val redactor = DiagnosticRedactor("export-after-privacy-enabled")
        val output = redactor.redactLine(header)
        for (secret in listOf("cleartext-session", "cleartext-operation", "com.example.secret", "2026-12-12", "Alice"))
            assertFalse(secret, output.contains(secret))
        val parsed = JSONObject(output)
        val retained = parsed.getJSONObject("completedOperations").getJSONArray("records").getJSONObject(0)
        val detailed = JSONObject(redactor.redactLine(summary))
        assertFalse(retained.has("time"))
        assertEquals("PARTIAL", retained.getString("status"))
        assertEquals("operation_complete", retained.getString("step"))
        assertEquals(170, retained.getInt("failed"))
        assertEquals(0, retained.getInt("changed"))
        assertEquals(detailed.getString("session"), retained.getString("session"))
        assertEquals(detailed.getString("operation"), retained.getString("operation"))
        assertEquals(retained.getString("session"), parsed.getJSONObject("detailRetention")
            .getJSONArray("sessions").getJSONObject(0).getString("session"))
    }

    @Test fun actionableTargetDiagnosticsRetainOnlyApprovedCategoriesAndNextSteps() {
        val input = """{"targetDetails":[{"target":"com.example.private","categories":["PACKAGE_STATE_UNAVAILABLE","secret-category"],"nextStep":"RECONNECT_AND_RETRY","rawError":"Private account Alice"}]}"""
        val output = DiagnosticRedactor("target-export").redactLine(input)
        for (secret in listOf("com.example.private", "secret-category", "Alice")) assertFalse(output.contains(secret))
        val details = JSONObject(output).getJSONArray("targetDetails").getJSONObject(0)
        assertTrue(details.getString("target").startsWith("app_"))
        assertEquals("PACKAGE_STATE_UNAVAILABLE", details.getJSONArray("categories").getString(0))
        assertEquals("[text removed]", details.getJSONArray("categories").getString(1))
        assertEquals("RECONNECT_AND_RETRY", details.getString("nextStep"))
        assertEquals("[text removed]", details.getString("rawError"))
    }
}
