package com.aistra.hail.firewall.privacy

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiagnosticRedactorTest {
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
}
