package com.aistra.hail.firewall.trackers

import java.nio.ByteBuffer

/** Built once per bundled database. Catalog strings are literal names, never executable regexes. */
internal class TrackerSignatureIndex(trackers: List<Tracker>) {
    private val prefixes = HashMap<String, MutableSet<Int>>()
    private val simpleNames = HashMap<String, MutableSet<Int>>()
    private val components = HashMap<String, MutableSet<Int>>()

    init {
        trackers.forEach { tracker ->
            val code = tracker.signatures.mapNotNull(::normalize)
            val declared = tracker.componentSignatures.mapNotNull(::normalize)
            require(code.isNotEmpty() || declared.isNotEmpty()) { "Catalog entry has no supported literal signatures" }
            code.forEach { signature ->
                val map = if ('.' in signature) prefixes else simpleNames
                map.getOrPut(signature) { linkedSetOf() }.add(tracker.id)
            }
            declared.forEach { signature ->
                components.getOrPut(signature) { linkedSetOf() }.add(tracker.id)
            }
        }
    }

    fun matchClass(name: String, evidence: MutableMap<Int, MutableSet<String>>, origin: String) {
        add(components[name], "$origin: $name", evidence)
        var end = name.length
        while (end > 0) {
            add(prefixes[name.substring(0, end)], "$origin: $name", evidence)
            end = name.lastIndexOf('.', end - 1)
        }
        val simple = name.substringAfterLast('.')
        add(simpleNames[simple], "$origin: $name", evidence)
        // An inner class is also evidence of the literal enclosing class signature.
        if ('$' in simple) {
            add(simpleNames[simple.substringBefore('$')], "$origin: $name", evidence)
            add(prefixes[name.substringBefore('$')], "$origin: $name", evidence)
        }
    }

    fun matchComponent(name: String, evidence: MutableMap<Int, MutableSet<String>>) {
        matchClass(name, evidence, "Manifest")
        add(components[name], "Manifest: $name", evidence)
    }

    private fun add(ids: Set<Int>?, value: String, evidence: MutableMap<Int, MutableSet<String>>) {
        ids?.forEach { id ->
            val examples = evidence.getOrPut(id) { linkedSetOf() }
            if (examples.size < MAX_EVIDENCE_PER_TRACKER) examples.add(value)
        }
    }

    companion object {
        const val MAX_EVIDENCE_PER_TRACKER = 3
        private val LITERAL_NAME = Regex("[A-Za-z_\\$][A-Za-z0-9_\\$]*(?:[./][A-Za-z_\\$][A-Za-z0-9_\\$]*)*")
        private fun normalize(value: String): String? = value.trim().trim('.').takeIf {
            it.length in 4..1024 && LITERAL_NAME.matches(it)
        }?.replace('/', '.')
    }
}

/** Reads defined classes, not incidental strings or class references to absent SDKs. */
internal object DexTrackerReader {
    data class Outcome(val complete: Boolean, val classesRead: Int)
    private const val HEADER_SIZE = 112
    private const val MAX_ITEMS = 2_000_000
    private const val MAX_DESCRIPTOR_BYTES = 4096

    fun scan(
        dex: ByteArray,
        index: TrackerSignatureIndex,
        evidence: MutableMap<Int, MutableSet<String>>,
        checkCancelled: () -> Unit = {},
    ): Outcome = scan(ByteBuffer.wrap(dex), index, evidence, checkCancelled)

    internal fun scan(
        dex: ByteBuffer,
        index: TrackerSignatureIndex,
        evidence: MutableMap<Int, MutableSet<String>>,
        checkCancelled: () -> Unit = {},
    ): Outcome {
        if (dex.limit() < HEADER_SIZE || dex[0] != 100.toByte() || dex[1] != 101.toByte() ||
            dex[2] != 120.toByte() || dex[3] != 10.toByte() || dex[7] != 0.toByte()
        ) return Outcome(false, 0)
        val version = String(ByteArray(3) { dex[4 + it] }, Charsets.US_ASCII).toIntOrNull()
        // Container DEX 041 and compact DEX need their own offsets; do not report them clean.
        if (version == null || version !in 35..40 || u32(dex, 36) != HEADER_SIZE.toLong() ||
            u32(dex, 40) != 0x12345678L || u32(dex, 32) != dex.limit().toLong()
        ) return Outcome(false, 0)
        val strings = table(dex, 56, 60, 4) ?: return Outcome(false, 0)
        val types = table(dex, 64, 68, 4) ?: return Outcome(false, 0)
        val classes = table(dex, 96, 100, 32) ?: return Outcome(false, 0)
        var complete = true
        var read = 0
        repeat(classes.first) { i ->
            if (i % 256 == 0) checkCancelled()
            val typeId = u32(dex, classes.second + i * 32)
            if (typeId >= types.first || typeId < 0) {
                complete = false
                return@repeat
            }
            val stringId = u32(dex, types.second + typeId.toInt() * 4)
            if (stringId >= strings.first || stringId < 0) {
                complete = false
                return@repeat
            }
            val dataOffset = u32(dex, strings.second + stringId.toInt() * 4)
            val descriptor = descriptor(dex, dataOffset)
            if (descriptor == null) {
                complete = false
                return@repeat
            }
            read++
            index.matchClass(descriptor, evidence, "DEX")
        }
        return Outcome(complete, read)
    }

    private fun table(dex: ByteBuffer, sizeAt: Int, offsetAt: Int, width: Int): Pair<Int, Int>? {
        val count = u32(dex, sizeAt)
        val offset = u32(dex, offsetAt)
        if (count !in 0..MAX_ITEMS.toLong()) return null
        if (count == 0L) return if (offset == 0L || offset in HEADER_SIZE.toLong()..dex.limit().toLong()) 0 to 0 else null
        if (offset < HEADER_SIZE || offset + count * width > dex.limit()) return null
        return count.toInt() to offset.toInt()
    }

    private fun descriptor(bytes: ByteBuffer, offset: Long): String? {
        if (offset !in HEADER_SIZE.toLong() until bytes.limit().toLong()) return null
        var p = offset.toInt()
        var length = 0L
        var terminated = false
        for (i in 0..4) {
            if (p >= bytes.limit()) return null
            val value = bytes[p++].toInt() and 0xff
            if (i == 4 && value > 15) return null
            length = length or ((value and 0x7f).toLong() shl (i * 7))
            if (value and 0x80 == 0) { terminated = true; break }
        }
        if (!terminated || length < 3 || length > MAX_DESCRIPTOR_BYTES) return null
        val start = p
        while (p < bytes.limit() && bytes[p] != 0.toByte() && p - start <= MAX_DESCRIPTOR_BYTES) p++
        if (p >= bytes.limit() || p - start > MAX_DESCRIPTOR_BYTES || p - start < 3 ||
            bytes[start] != 'L'.code.toByte() || bytes[p - 1] != ';'.code.toByte()
        ) return null
        return String(ByteArray(p - start - 2) { bytes[start + 1 + it] }, Charsets.UTF_8).replace('/', '.')
    }

    internal fun u32(bytes: ByteArray, offset: Int): Long = u32(ByteBuffer.wrap(bytes), offset)

    private fun u32(bytes: ByteBuffer, offset: Int): Long {
        if (offset < 0 || offset.toLong() + 4 > bytes.limit()) return -1
        return (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)
    }
}
