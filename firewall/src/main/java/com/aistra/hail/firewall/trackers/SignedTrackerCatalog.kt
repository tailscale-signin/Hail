package com.aistra.hail.firewall.trackers

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.PublicKey
import java.security.Signature

/** Offline data format. Trust comes from the installed APK, never from this document. */
internal object SignedTrackerCatalog {
    const val MAX_PAYLOAD_BYTES = 2 * 1024 * 1024
    const val MAX_ENVELOPE_BYTES = 3 * 1024 * 1024
    private const val MAX_DEFINITIONS = 10_000
    private const val MAX_SIGNATURES = 50_000
    private val literalClass = Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")

    data class Verified(val revision: Long, val payload: String, val trackers: List<Tracker>, val stamp: String)

    fun verify(envelope: ByteArray, currentSigners: Map<String, PublicKey>, newerThan: Long = 0): Verified {
        require(envelope.size in 1..MAX_ENVELOPE_BYTES) { "Catalog file is too large or empty" }
        require(currentSigners.isNotEmpty() && currentSigners.size <= 8) { "Current Hail publisher identity is unavailable" }
        val root = JSONObject(boundedJson(utf8(envelope)))
        requireKeys(root, setOf("format", "payload", "signatures"))
        require(root.get("format") == "hail-tracker-catalog-v1") { "Unsupported catalog format" }
        val encoded = string(root, "payload", ((MAX_PAYLOAD_BYTES + 2) / 3) * 4)
        val payload = decode(encoded, MAX_PAYLOAD_BYTES)
        val signatures = root.getJSONArray("signatures")
        require(signatures.length() == currentSigners.size) { "Every current Hail APK signer must approve this catalog" }
        val seen = hashSetOf<String>()
        for (i in 0 until signatures.length()) {
            val item = signatures.getJSONObject(i)
            requireKeys(item, setOf("key_sha256", "signature"))
            val keyId = string(item, "key_sha256", 64)
            require(keyId.matches(Regex("[0-9a-f]{64}")) && seen.add(keyId)) { "Invalid or duplicate signer" }
            val key = requireNotNull(currentSigners[keyId]) { "Catalog is not signed by the current Hail publisher" }
            val signature = decode(string(item, "signature", 16_384), 12_288)
            val algorithm = when (key.algorithm) {
                "RSA" -> "SHA256withRSA"
                "EC" -> "SHA256withECDSA"
                else -> throw IllegalArgumentException("Unsupported publisher key type")
            }
            require(Signature.getInstance(algorithm).run {
                initVerify(key); update(payload); verify(signature)
            }) { "Catalog signature is invalid" }
        }
        require(seen == currentSigners.keys) { "Every current Hail APK signer must approve this catalog" }
        return validatePayload(payload, newerThan)
    }

    internal fun validatePayload(bytes: ByteArray, newerThan: Long): Verified {
        require(bytes.size in 1..MAX_PAYLOAD_BYTES) { "Catalog payload is too large or empty" }
        val payload = utf8(bytes)
        val root = JSONObject(boundedJson(payload))
        requireKeys(root, setOf("schema_version", "revision", "source_name", "trackers"))
        require(integer(root, "schema_version") == 1L) { "Unsupported catalog schema" }
        val revision = integer(root, "revision")
        require(revision > newerThan && revision > 0) { "Catalog revision must be newer than the accepted revision" }
        string(root, "source_name", 160)
        val entries = root.getJSONArray("trackers")
        require(entries.length() in 1..MAX_DEFINITIONS) { "Invalid catalog definition count" }
        val ids = hashSetOf<Long>()
        var signatureCount = 0
        for (i in 0 until entries.length()) {
            val item = entries.getJSONObject(i)
            requireKeys(item, setOf("id", "name", "categories", "website", "signatures", "source", "is_tracker", "component_signatures"),
                setOf("id", "name", "categories", "signatures", "is_tracker", "component_signatures"))
            val id = integer(item, "id")
            require(id in 0..Int.MAX_VALUE.toLong() && ids.add(id)) { "Invalid or duplicate definition ID" }
            string(item, "name", 160)
            strings(item.getJSONArray("categories"), 16, 80)
            if (item.has("source")) string(item, "source", 160)
            if (item.has("website")) {
                val website = string(item, "website", 2048, allowEmpty = true)
                require(website.isEmpty() || runCatching {
                    val uri = java.net.URI(website)
                    uri.scheme in setOf("https", "http") && !uri.host.isNullOrEmpty() && uri.userInfo == null
                }.getOrDefault(false)) { "Invalid SDK website" }
            }
            require(item.get("is_tracker") is Boolean) { "Invalid tracker classification" }
            val classes = strings(item.getJSONArray("signatures"), 128, 256) +
                strings(item.getJSONArray("component_signatures"), 128, 256)
            require(classes.isNotEmpty() && classes.all { it.length >= 4 && literalClass.matches(it) }) {
                "Catalog matches must be supported literal class or package names"
            }
            signatureCount += classes.size
            require(signatureCount <= MAX_SIGNATURES) { "Catalog contains too many signatures" }
        }
        val definitions = TrackerCatalogData.parse(payload)
        require(definitions.size == entries.length()) { "Catalog contains invalid definitions" }
        return Verified(revision, payload, definitions, TrackerCatalogData.sha256(bytes))
    }

    internal fun keyId(key: PublicKey): String = TrackerCatalogData.sha256(key.encoded)

    /** Byte bounds alone do not stop a tiny, deeply nested document overflowing a JSON parser. */
    internal fun boundedJson(text: String): String {
        var depth = 0
        var quoted = false
        var escaped = false
        for (character in text) {
            if (quoted) {
                if (escaped) escaped = false
                else when (character) {
                    '\\' -> escaped = true
                    '"' -> quoted = false
                }
            } else when (character) {
                '"' -> quoted = true
                '{', '[' -> { depth++; require(depth <= 8) { "Catalog JSON nesting exceeds its limit" } }
                '}', ']' -> { depth--; require(depth >= 0) { "Invalid catalog JSON nesting" } }
                '\'' -> throw IllegalArgumentException("Catalog JSON must use standard string quoting")
            }
        }
        require(!quoted && depth == 0) { "Incomplete catalog JSON" }
        return text
    }

    private fun decode(value: String, maxBytes: Int): ByteArray {
        require(value.length <= ((maxBytes + 2) / 3) * 4) { "Encoded catalog value is too large" }
        // RFC 4648 standard alphabet, mandatory padding and no ignored characters. Kept here
        // instead of java.util.Base64 so the importer also works on the supported API 23 floor.
        require(value.isNotEmpty() && value.length % 4 == 0) { "Invalid base64 length" }
        val padding = if (value.endsWith("==")) 2 else if (value.endsWith("=")) 1 else 0
        val size = value.length / 4 * 3 - padding
        require(size <= maxBytes) { "Catalog value is too large" }
        val result = ByteArray(size)
        fun digit(c: Char): Int = when (c) {
            in 'A'..'Z' -> c.code - 'A'.code
            in 'a'..'z' -> c.code - 'a'.code + 26
            in '0'..'9' -> c.code - '0'.code + 52
            '+' -> 62
            '/' -> 63
            else -> throw IllegalArgumentException("Invalid base64 alphabet")
        }
        var output = 0
        for (offset in value.indices step 4) {
            val last = offset == value.length - 4
            val a = digit(value[offset])
            val b = digit(value[offset + 1])
            val c = if (last && padding == 2) 0 else digit(value[offset + 2])
            val d = if (last && padding > 0) 0 else digit(value[offset + 3])
            if (last && padding == 2) require(b and 15 == 0 && value[offset + 2] == '=') { "Invalid base64 padding" }
            if (last && padding == 1) require(c and 3 == 0) { "Invalid base64 padding" }
            result[output++] = ((a shl 2) or (b shr 4)).toByte()
            if (output < size) result[output++] = ((b shl 4) or (c shr 2)).toByte()
            if (output < size) result[output++] = ((c shl 6) or d).toByte()
        }
        return result
    }

    private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()

    private fun string(root: JSONObject, key: String, max: Int, allowEmpty: Boolean = false): String {
        val value = root.get(key)
        require(value is String && value.length <= max && (allowEmpty || value.isNotBlank()) &&
            value.none { it.code < 32 || it.code == 127 }) { "Invalid catalog field: $key" }
        return value
    }

    private fun integer(root: JSONObject, key: String): Long {
        val value = root.get(key)
        require(value is Int || value is Long) { "Invalid integer field: $key" }
        return (value as Number).toLong()
    }

    private fun strings(array: JSONArray, count: Int, length: Int): List<String> {
        require(array.length() <= count) { "Catalog list is too large" }
        return (0 until array.length()).map {
            val value = array.get(it)
            require(value is String && value.isNotBlank() && value.length <= length && value.none { c -> c.code < 32 }) {
                "Invalid catalog list entry"
            }
            value
        }.also { require(it.distinct().size == it.size) { "Duplicate catalog list entry" } }
    }

    internal fun requireKeys(root: JSONObject, allowed: Set<String>, required: Set<String> = allowed) {
        val keys = root.keys().asSequence().toSet()
        require(keys.all { it in allowed } && keys.containsAll(required)) { "Unsupported or missing catalog fields" }
    }
}

/** The entire accepted revision and both candidates are replaced as one atomic document. */
internal data class TrackerCatalogArchive(val highestRevision: Long, val active: String?, val previous: String?) {
    fun encode(): ByteArray = JSONObject().put("format", 1).put("highest_revision", highestRevision)
        .put("active", active ?: JSONObject.NULL).put("previous", previous ?: JSONObject.NULL)
        .toString().toByteArray(Charsets.UTF_8)

    fun verified(signers: Map<String, PublicKey>): SignedTrackerCatalog.Verified? =
        listOfNotNull(active, previous).firstNotNullOfOrNull { candidate ->
            runCatching { SignedTrackerCatalog.verify(candidate.toByteArray(Charsets.UTF_8), signers) }
                .getOrNull()?.takeIf { it.revision <= highestRevision }
        }

    fun accept(envelope: ByteArray, signers: Map<String, PublicKey>): Pair<TrackerCatalogArchive, SignedTrackerCatalog.Verified> {
        val verified = SignedTrackerCatalog.verify(envelope, signers, highestRevision)
        val prior = listOfNotNull(active, previous).firstOrNull { candidate ->
            runCatching { SignedTrackerCatalog.verify(candidate.toByteArray(Charsets.UTF_8), signers) }
                .getOrNull()?.revision?.let { it <= highestRevision } == true
        }
        return TrackerCatalogArchive(verified.revision, envelope.toString(Charsets.UTF_8), prior) to verified
    }

    companion object {
        const val MAX_ARCHIVE_BYTES = SignedTrackerCatalog.MAX_ENVELOPE_BYTES * 2 + 4096
        val EMPTY = TrackerCatalogArchive(0, null, null)
        fun decode(bytes: ByteArray): TrackerCatalogArchive {
            require(bytes.size in 1..MAX_ARCHIVE_BYTES) { "Saved catalog exceeds its limit" }
            val root = JSONObject(SignedTrackerCatalog.boundedJson(bytes.toString(Charsets.UTF_8)))
            SignedTrackerCatalog.requireKeys(root, setOf("format", "highest_revision", "active", "previous"))
            require(root.get("format") == 1) { "Unsupported saved catalog format" }
            val revision = root.get("highest_revision")
            require((revision is Int || revision is Long) && (revision as Number).toLong() > 0) { "Invalid saved revision" }
            fun candidate(key: String): String? {
                if (root.isNull(key)) return null
                val value = root.get(key)
                require(value is String && value.toByteArray(Charsets.UTF_8).size <= SignedTrackerCatalog.MAX_ENVELOPE_BYTES) { "Invalid saved catalog" }
                return value
            }
            return TrackerCatalogArchive((revision as Number).toLong(), candidate("active"), candidate("previous"))
        }
    }
}

/** Storage is injected so interrupted commits can be exercised without an Android runtime. */
internal class TrackerCatalogTransaction(
    private val read: () -> ByteArray?,
    private val replaceAtomically: (ByteArray) -> Unit,
) {
    fun load(): TrackerCatalogArchive = read()?.let(TrackerCatalogArchive::decode) ?: TrackerCatalogArchive.EMPTY
    fun install(envelope: ByteArray, signers: Map<String, PublicKey>): SignedTrackerCatalog.Verified {
        // A corrupt saved revision deliberately blocks imports instead of silently allowing rollback.
        val (next, verified) = load().accept(envelope, signers)
        val encoded = next.encode()
        require(encoded.size <= TrackerCatalogArchive.MAX_ARCHIVE_BYTES) { "Saved catalog exceeds its limit" }
        replaceAtomically(encoded)
        return verified
    }
}
