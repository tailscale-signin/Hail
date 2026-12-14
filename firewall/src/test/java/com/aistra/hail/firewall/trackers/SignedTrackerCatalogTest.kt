package com.aistra.hail.firewall.trackers

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class SignedTrackerCatalogTest {
    companion object {
        private val signer = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        private val other = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    }
    private val trusted = mapOf(SignedTrackerCatalog.keyId(signer.public) to signer.public)
    private fun payload(revision: Long = 1, name: String = "Example"): ByteArray = JSONObject()
        .put("schema_version", 1).put("revision", revision).put("source_name", "Fixture")
        .put("trackers", JSONArray().put(JSONObject().put("id", 1).put("name", name)
            .put("categories", JSONArray().put("Analytics"))
            .put("website", "https://example.test/sdk").put("is_tracker", true)
            .put("signatures", JSONArray().put("com.example.sdk"))
            .put("component_signatures", JSONArray())))
        .toString().toByteArray()

    private fun envelope(payload: ByteArray, signers: List<KeyPair> = listOf(signer)): ByteArray = JSONObject()
        .put("format", "hail-tracker-catalog-v1").put("payload", Base64.getEncoder().encodeToString(payload))
        .put("signatures", JSONArray().also { signatures -> signers.forEach { key ->
            val signature = Signature.getInstance(if (key.public.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA")
                .run { initSign(key.private); update(payload); sign() }
            signatures.put(JSONObject().put("key_sha256", SignedTrackerCatalog.keyId(key.public))
                .put("signature", Base64.getEncoder().encodeToString(signature)))
        } }).toString().toByteArray()

    @Test fun `valid publisher signature authorizes data but not execution`() {
        val catalog = SignedTrackerCatalog.verify(envelope(payload()), trusted)
        assertEquals(1L, catalog.revision)
        assertEquals("Example", catalog.trackers.single().name)
        assertEquals(listOf("com.example.sdk"), catalog.trackers.single().signatures)
    }

    @Test fun `tampering and foreign publishers are rejected`() {
        val tampered = JSONObject(envelope(payload()).toString(Charsets.UTF_8))
            .put("payload", Base64.getEncoder().encodeToString(payload(name = "Changed"))).toString().toByteArray()
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(tampered, trusted) }
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(envelope(payload(), listOf(other)), trusted) }
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(envelope(payload()), emptyMap()) }
    }

    @Test fun `all current signers are required and historical or extra signers are not trusted`() {
        val two = trusted + (SignedTrackerCatalog.keyId(other.public) to other.public)
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(envelope(payload()), two) }
        assertEquals(1L, SignedTrackerCatalog.verify(envelope(payload(), listOf(signer, other)), two).revision)
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(envelope(payload(), listOf(signer, other)), trusted) }
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(envelope(payload(), listOf(signer, signer)), two) }
    }

    @Test fun `signature does not bypass strict schema or literal definitions`() {
        val malformed = listOf(
            JSONObject(payload().toString(Charsets.UTF_8)).put("schema_version", 2),
            JSONObject(payload().toString(Charsets.UTF_8)).put("revision", 1.5),
            JSONObject(payload().toString(Charsets.UTF_8)).put("network_url", "https://example.test"),
            JSONObject(payload().toString(Charsets.UTF_8)).apply {
                getJSONArray("trackers").getJSONObject(0).put("signatures", JSONArray().put("com.example.*"))
            },
            JSONObject(payload().toString(Charsets.UTF_8)).apply {
                getJSONArray("trackers").getJSONObject(0).put("signatures", JSONArray().put("a.b"))
            },
            JSONObject(payload().toString(Charsets.UTF_8)).apply {
                getJSONArray("trackers").getJSONObject(0).put("website", "javascript:alert(1)")
            },
            JSONObject(payload().toString(Charsets.UTF_8)).apply {
                getJSONArray("trackers").put(getJSONArray("trackers").getJSONObject(0))
            },
        )
        malformed.forEach { body ->
            assertThrows(IllegalArgumentException::class.java) {
                SignedTrackerCatalog.verify(envelope(body.toString().toByteArray()), trusted)
            }
        }
    }

    @Test fun `oversized envelope and oversized encoded payload reject before decoding`() {
        assertThrows(IllegalArgumentException::class.java) {
            SignedTrackerCatalog.verify(ByteArray(SignedTrackerCatalog.MAX_ENVELOPE_BYTES + 1), trusted)
        }
        val huge = JSONObject(envelope(payload()).toString(Charsets.UTF_8))
            .put("payload", "A".repeat(((SignedTrackerCatalog.MAX_PAYLOAD_BYTES + 2) / 3) * 4 + 4))
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(huge.toString().toByteArray(), trusted) }
        val padded = JSONObject(envelope(payload()).toString(Charsets.UTF_8)).apply {
            put("payload", getString("payload") + "\n")
        }
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(padded.toString().toByteArray(), trusted) }
    }

    @Test fun `deep unsigned JSON is rejected before recursive parsing`() {
        val input = ("{\"payload\":" + "[".repeat(20_000) + "0" + "]".repeat(20_000) + "}").toByteArray()
        assertThrows(IllegalArgumentException::class.java) { SignedTrackerCatalog.verify(input, trusted) }
        assertEquals("{\"source\":\"literal { braces } and an apostrophe's value\"}",
            SignedTrackerCatalog.boundedJson("{\"source\":\"literal { braces } and an apostrophe's value\"}"))
    }

    @Test fun `rollback and equal revisions remain rejected after recovery of previous data`() {
        val first = TrackerCatalogArchive.EMPTY.accept(envelope(payload(1)), trusted).first
        val second = first.accept(envelope(payload(2)), trusted).first
        assertEquals(2L, TrackerCatalogArchive.decode(second.encode()).verified(trusted)?.revision)
        val recovered = second.copy(active = "corrupt")
        assertEquals(1L, recovered.verified(trusted)?.revision)
        assertThrows(IllegalArgumentException::class.java) { recovered.accept(envelope(payload(1)), trusted) }
        assertThrows(IllegalArgumentException::class.java) { recovered.accept(envelope(payload(2)), trusted) }
        assertEquals(3L, recovered.accept(envelope(payload(3)), trusted).second.revision)
    }

    @Test fun `interrupted replacement leaves the previously accepted revision available`() {
        var persisted: ByteArray? = null
        var interrupt = false
        val store = TrackerCatalogTransaction({ persisted }) { candidate ->
            if (interrupt) throw IOException("Simulated failed atomic commit")
            persisted = candidate.copyOf()
        }
        store.install(envelope(payload(1)), trusted)
        val original = persisted!!.copyOf()
        interrupt = true
        assertThrows(IOException::class.java) { store.install(envelope(payload(2)), trusted) }
        assertArrayEquals(original, persisted)
        assertEquals(1L, store.load().verified(trusted)?.revision)
        interrupt = false
        assertEquals(2L, store.install(envelope(payload(2)), trusted).revision)
    }

    @Test fun `corrupt saved revision blocks new imports and cannot reset the rollback floor`() {
        val store = TrackerCatalogTransaction({ "broken".toByteArray() }) { fail("Must not replace corrupt revision state") }
        assertThrows(Exception::class.java) { store.install(envelope(payload(1)), trusted) }
    }

    @Test fun `a signed revision has a distinct catalog identity even with unchanged definition count`() {
        val old = SignedTrackerCatalog.verify(envelope(payload(1)), trusted)
        val new = SignedTrackerCatalog.verify(envelope(payload(2, "Renamed definition")), trusted, old.revision)
        assertNotEquals(old.stamp, new.stamp)
        assertEquals(old.trackers.size, new.trackers.size)
    }
}
