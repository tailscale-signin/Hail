package com.aistra.hail.firewall.utils

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FirewallControlTraceTest {
    private fun preferences(raw: String): SharedPreferences = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, _ ->
        if (method.name == "getString") raw else error("Export must only read the saved trace")
    } as SharedPreferences

    private fun event(id: Int) = JSONObject().put("requestId", id).put("source", "QUICK_SETTINGS")
        .put("action", "TOGGLE").put("phase", "COMPLETED").put("boot", 5)
        .put("atElapsedMs", 100).put("durationMs", 20).put("requestedEnabled", false)
        .put("manualIntent", false).put("result", "PARTIAL").put("protection", "PARTIAL")
        .put("verified", 1).put("pending", 2).put("automaticProtection", true)
        .put("categories", JSONArray(listOf("UID_BATCH_READBACK", "PRIVATE_PACKAGE_VALUE")))

    @Test fun exportBoundsHistoryAndDropsUnknownFieldsAndCategories() {
        val saved = JSONArray()
        for (id in 1..25) saved.put(event(id).put("package", "private.package"))
        val snapshot = FirewallControlTrace.snapshot(preferences(saved.toString()))
        assertEquals(16, snapshot.length())
        assertEquals(10, snapshot.getJSONObject(0).getInt("requestId"))
        assertEquals(25, snapshot.getJSONObject(15).getInt("requestId"))
        assertFalse(snapshot.toString().contains("private.package"))
        assertFalse(snapshot.toString().contains("PRIVATE_PACKAGE_VALUE"))
        assertTrue(snapshot.toString().contains("UID_BATCH_READBACK"))
    }

    @Test fun malformedOrUnrecognizedSavedEventsNeverBecomeControlEvidence() {
        val saved = JSONArray().put(event(1).put("source", "private.package"))
            .put(event(2).put("result", "invented")).put(event(3).put("pending", -1)).put(event(4))
        assertEquals(1, FirewallControlTrace.snapshot(preferences(saved.toString())).length())
        assertEquals(0, FirewallControlTrace.snapshot(preferences("not json")).length())
        assertEquals(0, FirewallControlTrace.snapshot(preferences("x".repeat(32_769))).length())
    }

    @Test fun widgetAndFloatingControlsRetainTheirOwnSanitizedSource() {
        val sources = listOf(FirewallControlTrace.Source.WIDGET, FirewallControlTrace.Source.FLOATING_BUTTON)
        val saved = JSONArray()
        sources.forEachIndexed { index, source -> saved.put(event(index + 1).put("source", source.name)) }
        val snapshot = FirewallControlTrace.snapshot(preferences(saved.toString()))
        assertEquals(sources.map { it.name }, (0 until snapshot.length()).map { snapshot.getJSONObject(it).getString("source") })
    }
}
