package com.aistra.hail.firewall.trackers

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class ManifestTrackerReaderTest {
    @Test fun `binary manifest exposes declarations and real boot intent actions`() {
        val outcome = ManifestTrackerReader.scan(manifest(), "test.app", 35)
        assertTrue(outcome.complete)
        assertEquals(listOf("android.permission.CAMERA"), outcome.permissions)
        val receiver = outcome.components.single { it.type == "receiver" }
        assertEquals("test.app.StartReceiver", receiver.name)
        assertTrue(receiver.bootReceiver)
        assertFalse(receiver.exported)
        assertTrue(receiver.enabled)
        val service = outcome.components.single { it.type == "service" }
        assertEquals("com.example.sdk.Service", service.name)
        assertFalse(service.bootReceiver)
        assertFalse(service.enabled)
    }

    @Test fun `wrong package truncated chunks and invalid pools never become complete`() {
        val bytes = manifest()
        assertFalse(ManifestTrackerReader.scan(bytes, "another.app", 35).complete)
        assertFalse(ManifestTrackerReader.scan(bytes.copyOf(bytes.size - 3), "test.app", 35).complete)
        val badPool = bytes.copyOf().also { putInt(it, 8 + 8, Int.MAX_VALUE) }
        assertFalse(ManifestTrackerReader.scan(badPool, "test.app", 35).complete)
        val badChunk = bytes.copyOf().also { putInt(it, 8 + 4, Int.MAX_VALUE) }
        assertFalse(ManifestTrackerReader.scan(badChunk, "test.app", 35).complete)
    }

    @Test fun `an action string without a receiver intent filter is not boot evidence`() {
        val outcome = ManifestTrackerReader.scan(manifest(bootAction = "android.intent.action.VIEW"), "test.app", 35)
        assertTrue(outcome.complete)
        assertFalse(outcome.components.any { it.bootReceiver })
    }

    @Test fun `no manifest declaration is incomplete`() {
        val empty = ByteArray(8).also { putShort(it, 0, 3); putShort(it, 2, 8); putInt(it, 4, 8) }
        assertFalse(ManifestTrackerReader.scan(empty, "test.app", 35).complete)
    }

    private fun manifest(bootAction: String = "android.intent.action.BOOT_COMPLETED"): ByteArray {
        val android = "http://schemas.android.com/apk/res/android"
        val strings = listOf(android, "manifest", "package", "test.app", "uses-permission", "name",
            "android.permission.CAMERA", "application", "receiver", ".StartReceiver", "exported", "false",
            "intent-filter", "action", bootAction, "service", "com.example.sdk.Service", "enabled")
        fun index(value: String) = strings.indexOf(value).also { require(it >= 0) }
        val stringData = ByteArrayOutputStream()
        val offsets = strings.map { value ->
            val offset = stringData.size()
            val encoded = value.toByteArray(Charsets.UTF_8)
            require(encoded.size < 128)
            stringData.write(value.length); stringData.write(encoded.size); stringData.write(encoded); stringData.write(0)
            offset
        }
        while (stringData.size() % 4 != 0) stringData.write(0)
        val pool = ByteArray(28 + offsets.size * 4 + stringData.size())
        putShort(pool, 0, 1); putShort(pool, 2, 28); putInt(pool, 4, pool.size)
        putInt(pool, 8, strings.size); putInt(pool, 16, 0x100); putInt(pool, 20, 28 + strings.size * 4)
        offsets.forEachIndexed { i, offset -> putInt(pool, 28 + i * 4, offset) }
        stringData.toByteArray().copyInto(pool, 28 + offsets.size * 4)
        val nodes = ByteArrayOutputStream()
        fun start(name: String, vararg attrs: Pair<String, String>) {
            val node = ByteArray(36 + attrs.size * 20)
            putShort(node, 0, 0x0102); putShort(node, 2, 16); putInt(node, 4, node.size)
            putInt(node, 12, -1); putInt(node, 16, -1); putInt(node, 20, index(name))
            putShort(node, 24, 20); putShort(node, 26, 20); putShort(node, 28, attrs.size)
            attrs.forEachIndexed { i, (key, value) ->
                val offset = 36 + i * 20
                putInt(node, offset, if (key == "package") -1 else index(android))
                putInt(node, offset + 4, index(key)); putInt(node, offset + 8, index(value))
                putShort(node, offset + 12, 8); node[offset + 15] = 3
                putInt(node, offset + 16, index(value))
            }
            nodes.write(node)
        }
        fun end(name: String) {
            val node = ByteArray(24)
            putShort(node, 0, 0x0103); putShort(node, 2, 16); putInt(node, 4, node.size)
            putInt(node, 12, -1); putInt(node, 16, -1); putInt(node, 20, index(name))
            nodes.write(node)
        }
        start("manifest", "package" to "test.app")
        start("uses-permission", "name" to "android.permission.CAMERA"); end("uses-permission")
        start("application")
        start("receiver", "name" to ".StartReceiver", "exported" to "false")
        start("intent-filter"); start("action", "name" to bootAction); end("action"); end("intent-filter")
        end("receiver")
        start("service", "name" to "com.example.sdk.Service", "enabled" to "false"); end("service")
        end("application"); end("manifest")
        return ByteArray(8 + pool.size + nodes.size()).also { output ->
            putShort(output, 0, 3); putShort(output, 2, 8); putInt(output, 4, output.size)
            pool.copyInto(output, 8); nodes.toByteArray().copyInto(output, 8 + pool.size)
        }
    }

    private fun putShort(bytes: ByteArray, offset: Int, value: Int) {
        repeat(2) { bytes[offset + it] = (value ushr (it * 8)).toByte() }
    }
    private fun putInt(bytes: ByteArray, offset: Int, value: Int) {
        repeat(4) { bytes[offset + it] = (value ushr (it * 8)).toByte() }
    }
}
