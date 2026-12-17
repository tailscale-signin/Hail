package com.aistra.hail.firewall.trackers

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.Signature
import android.util.Base64

/** Uses a test-only trust fixture, never a publisher key or a third-party app's traffic. */
@RunWith(AndroidJUnit4::class)
class SignedCatalogScanTest {
    @Test fun newVerifiedCatalogCannotReuseOldScanLabels() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val signers = mapOf(SignedTrackerCatalog.keyId(key.public) to key.public)
        fun catalog(revision: Int, prefix: String): SignedTrackerCatalog.Verified {
            val payload = JSONObject().put("schema_version", 1).put("revision", revision)
                .put("source_name", "Instrumentation fixture")
                .put("trackers", JSONArray().put(JSONObject().put("id", 1).put("name", "Test SDK")
                    .put("categories", JSONArray().put("Analytics")).put("is_tracker", true)
                    .put("signatures", JSONArray().put(prefix)).put("component_signatures", JSONArray())))
                .toString().toByteArray()
            val signature = Signature.getInstance("SHA256withRSA").run { initSign(key.private); update(payload); sign() }
            val envelope = JSONObject().put("format", "hail-tracker-catalog-v1")
                .put("payload", Base64.encodeToString(payload, Base64.NO_WRAP))
                .put("signatures", JSONArray().put(JSONObject().put("key_sha256", signers.keys.single())
                    .put("signature", Base64.encodeToString(signature, Base64.NO_WRAP)))).toString().toByteArray()
            return SignedTrackerCatalog.verify(envelope, signers)
        }
        // Inject only the already-verified immutable registry tuple. The separate verifier tests
        // exercise installed-signer policy; production has no test-key trust/import entry point.
        val field = TrackerRegistry::class.java.getDeclaredField("loaded").apply { isAccessible = true }
        val previous = field.get(TrackerRegistry)
        val user = Process.myUid() / 100_000
        try {
            val first = catalog(1, "com.aistra.hail.firewall.trackers")
            field.set(TrackerRegistry, TrackerRegistry.Loaded(first.trackers, first.stamp, TrackerSignatureIndex(first.trackers), 1))
            TrackerRepository.invalidateCatalog()
            val before = TrackerRepository.scan(context, context.packageName, user, refresh = true) as TrackerScanner.ScanResult.Success
            assertTrue(before.trackers.any { it.id == 1 })
            assertNotNull(TrackerRepository.cached(context, context.packageName, user))
            val second = catalog(2, "fixture.no.such.sdk")
            field.set(TrackerRegistry, TrackerRegistry.Loaded(second.trackers, second.stamp, TrackerSignatureIndex(second.trackers), 2))
            TrackerRepository.invalidateCatalog()
            assertNull(TrackerRepository.cached(context, context.packageName, user))
            val after = TrackerRepository.scan(context, context.packageName, user) as TrackerScanner.ScanResult.Success
            assertEquals(second.stamp, after.databaseStamp)
            assertTrue(after.trackers.isEmpty())
            assertEquals(before.installationStamp, after.installationStamp)
            assertTrue(after.addedIds.isEmpty() && after.removedIds.isEmpty())
        } finally {
            field.set(TrackerRegistry, previous)
            TrackerRepository.invalidateCatalog()
            TrackerScanner.invalidateDisk(context, context.packageName, user, forget = true)
        }
    }
}
