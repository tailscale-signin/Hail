package com.aistra.hail.ui.settings

import android.content.ContentValues
import android.provider.MediaStore
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.app.AppManager
import com.aistra.hail.utils.DecisionLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class DebugLogTest {
    @Test fun previewPowerFileHasOnlyOneRecordAndNoLogHistory() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val uri = requireNotNull(ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Hail-power-test-${System.nanoTime()}.jsonl")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/x-ndjson")
        }))
        try {
            DecisionLog.exportPreviewPower(uri)
            val lines = requireNotNull(ctx.contentResolver.openInputStream(uri)).bufferedReader().use { it.readLines() }
            val header = JSONObject(lines.single())
            assertEquals(ctx.packageName, header.getString("applicationId"))
            assertEquals("Hail decision log", header.getString("format"))
            assertFalse(header.has("firewall") || header.has("completedOperations"))
            val power = header.getJSONObject("asusPower")
            assertEquals(1, power.getInt("schema"))
            assertFalse(power.has("trace"))
            assertFalse(power.getBoolean("hardwarePowerVerified"))
            assertTrue(power.has("pendingSettings") && power.has("sessionGeneration"))
        } finally {
            ctx.contentResolver.delete(uri, null, null)
        }
    }

    @Test fun offByDefaultOrderedBoundedAndExportableAfterStopping() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val dir = File(ctx.noBackupFilesDir, "decision-log")
        assertFalse(DecisionLog.enabled)
        assertNull(DecisionLog.begin("test", "before_opt_in"))
        assertFalse(dir.exists())
        val uri = requireNotNull(ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Hail-log-test-${System.nanoTime()}.jsonl")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/x-ndjson")
        }))
        try {
            DecisionLog.setEnabled(true)
            assertTrue(prefs.getBoolean(DecisionLog.PREF, false))
            val missing = "example.hail.missing"
            AppManager.changeFrozen(listOf(missing, missing, ctx.packageName), true, source = "missing_package_test")
            DecisionLog.export(uri)
            val skipped = requireNotNull(ctx.contentResolver.openInputStream(uri)).bufferedReader().useLines { lines ->
                lines.map(::JSONObject).filter { it.optString("step") == "skipped" }
                    .map { it.getString("package") to it.getString("reason") }.toSet()
            }
            assertTrue((missing to "No installed package for this Android user") in skipped)
            assertTrue((missing to "Duplicate in the same request") in skipped)
            assertTrue((ctx.packageName to "Hail cannot freeze itself") in skipped)
            val completed = requireNotNull(DecisionLog.begin("retained_summary_test", "freeze"))
            completed.failure("example.retained.target", "READBACK_FAILED", "Fresh package state unavailable")
            completed.complete("FAILED", "failed" to 171, "changed" to 0)
            completed.complete("SUCCESS", "changed" to 171) // A duplicate completion cannot replace the first result.
            val trace = requireNotNull(DecisionLog.begin("test", "retention_test"))
            val padding = "sample ".repeat(80)
            repeat(4) { batch ->
                coroutineScope {
                    repeat(4) { writer -> launch(Dispatchers.Default) {
                        repeat(400) { index -> trace.event("sample", null, "writer" to writer,
                            "index" to batch * 400 + index, "detail" to padding) }
                    } }
                }
                // Exercise the snapshot barrier while recording, below the bounded queue capacity.
                DecisionLog.export(uri)
            }
            trace.event("captured_last")
            DecisionLog.setEnabled(false)
            assertFalse(prefs.getBoolean(DecisionLog.PREF, true))
            trace.event("after_opt_out")
            assertNull(DecisionLog.begin("test", "after_opt_out"))
            DecisionLog.export(uri)
            val lines = requireNotNull(ctx.contentResolver.openInputStream(uri)).bufferedReader().use { it.readLines() }
            val header = JSONObject(lines.first())
            assertFalse(header.getBoolean("recordingAtExport"))
            assertEquals(0L, header.getLong("writeErrorsThisProcess"))
            val firewall = header.getJSONObject("firewall")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                assertTrue("Ordinary debug exports include firewall evidence", firewall.getBoolean("available"))
                val current = firewall.getJSONObject("currentNetworkVerification")
                assertTrue("Explicit verification must remain read-only", current.getBoolean("readOnly"))
                assertFalse("UID rule readback is not a packet connectivity test", current.getBoolean("packetConnectivityTest"))
                assertFalse("UID rule readback does not verify package identity", current.getBoolean("appIdentityVerified"))
                val observed = current.getString("status") == "COMPLETED"
                assertEquals(observed, firewall.getBoolean("freshNetworkVerification"))
                assertEquals(if (observed) "SAVED_STATE_WITH_EXPLICIT_READBACK" else "SAVED_STATE",
                    firewall.getString("snapshotKind"))
                if (observed) {
                    assertTrue(current.getBoolean("currentBoot"))
                    assertEquals(current.getInt("checkedUidRules"),
                        current.getInt("verifiedUidRules") + current.getInt("unverifiedUidRules"))
                }
                assertTrue(firewall.has("manual") && firewall.has("automatic") && firewall.has("watcher"))
                assertFalse("The firewall snapshot must not include a package inventory", firewall.toString().contains(missing))
            } else assertEquals("UNSUPPORTED_ANDROID", firewall.getString("reason"))
            val writer = header.getJSONObject("writerThisProcess")
            assertEquals(0L, writer.getLong("droppedEvents"))
            assertEquals(0, writer.getInt("pendingEvents"))
            assertTrue(writer.getInt("peakPendingEvents") <= writer.getInt("eventLimit"))
            assertTrue(writer.getInt("peakPendingPayloadBytes") <= writer.getInt("payloadLimitBytes"))
            assertTrue(writer.getLong("flushes") > 0)
            val files = requireNotNull(dir.listFiles()).filter { it.extension == "jsonl" }
            assertEquals(2, files.size)
            assertTrue(files.sumOf { it.length() } <= header.getLong("retentionBytes"))
            val retention = header.getJSONObject("detailRetention")
            assertTrue(retention.getBoolean("truncated"))
            assertTrue(retention.getBoolean("olderSegmentsDiscarded"))
            assertEquals(lines.size - 1, retention.getInt("retainedEvents"))
            val summaries = header.getJSONObject("completedOperations")
            val summaryFiles = File(dir, "operation-summaries").listFiles().orEmpty().filter { it.extension == "jsonl" }
            assertTrue(summaryFiles.sumOf { it.length() } <= summaries.getLong("retentionBytes"))
            val summaryRows = summaries.getJSONArray("records")
            val retained = (0 until summaryRows.length()).map(summaryRows::getJSONObject)
                .filter { it.getString("source") == "retained_summary_test" }
            assertEquals(1, retained.size)
            assertEquals("FAILED", retained.single().getString("status"))
            assertEquals(171, retained.single().getInt("failed"))
            assertEquals(com.aistra.hail.BuildConfig.VERSION_CODE, retained.single().getInt("build"))
            assertEquals(com.aistra.hail.BuildConfig.GIT_COMMIT_SHA, retained.single().getString("buildCommit"))
            assertTrue(retained.single().has("bootCount"))
            assertTrue(retained.single().has("backendEpochAtStart"))
            assertEquals("READBACK_FAILED", retained.single().getJSONArray("failures")
                .getJSONObject(0).getString("category"))
            val events = lines.drop(1).map(::JSONObject)
            val seq = events.map { it.getLong("seq") }
            assertEquals(seq.sorted().distinct(), seq)
            assertTrue(seq.first() > 1)
            assertEquals("logging_stopped", events.last().getString("step"))
            assertEquals("captured_last", events[events.lastIndex - 1].getString("step"))
            assertFalse(events.any { it.getString("step") == "after_opt_out" })
            DecisionLog.clear()
            DecisionLog.export(uri)
            val cleared = requireNotNull(ctx.contentResolver.openInputStream(uri)).bufferedReader().use { it.readLines() }
            assertEquals(1, cleared.size) // The export header contains no events.
            val clearedHeader = JSONObject(cleared.single())
            assertEquals(ctx.packageName, clearedHeader.getString("applicationId"))
            assertEquals(com.aistra.hail.BuildConfig.VERSION_NAME, clearedHeader.getString("version"))
            assertTrue(clearedHeader.has("asusPower"))
            assertEquals(0, clearedHeader.getJSONObject("completedOperations").getInt("retained"))
            assertFalse(clearedHeader.getJSONObject("detailRetention").getBoolean("truncated"))
        } finally {
            DecisionLog.setEnabled(false)
            ctx.contentResolver.delete(uri, null, null)
        }
        Unit
    }
}
