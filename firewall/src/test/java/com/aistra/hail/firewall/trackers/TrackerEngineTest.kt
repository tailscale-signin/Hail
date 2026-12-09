package com.aistra.hail.firewall.trackers

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files

class TrackerEngineTest {
    private val tracker = Tracker(1, "Example", listOf("Analytics", "Advertisement"), "", listOf("com.example.sdk"))
    private val apk = ApkFingerprint("/data/app/pkg/base.apk", 1234, 1000, "content-sha256", true)
    private val fingerprint = ScanFingerprint("test.app", 0, 1, 100, 200, "database-sha256", listOf(apk), 10123)

    @Test fun `overlapping categories count an SDK once in each category`() {
        val counts = categoryCounts(listOf(tracker, tracker))
        assertEquals(1, counts[TrackerCategory.TRACKING])
        assertEquals(1, counts[TrackerCategory.ANALYTICS])
        assertEquals(1, counts[TrackerCategory.ADVERTISING])
        assertEquals(3, counts.size)
    }

    @Test fun `functional push component is not itself a tracker`() {
        assertEquals(setOf(TrackerCategory.PUSH), categoriesOf(tracker.copy(categories = listOf("Push"), isTracker = false)))
        assertTrue(TrackerCategory.PROFILING in categoriesOf(tracker.copy(categories = listOf("Identification"))))
        assertTrue(TrackerCategory.CRASH_REPORTING in categoriesOf(tracker.copy(categories = listOf("Crash reporting"))))
    }

    @Test fun `explicit Exodus link merges identities without duplicate tracker counts`() {
        val supplement = tracker.copy(name = "Second catalog name", categories = listOf("Push"), signatures = emptyList(),
            componentSignatures = listOf("com.example.sdk.PushService"), source = "Blocker catalog", isTracker = false)
        val merged = TrackerRegistry.merge(listOf(tracker), listOf(supplement))
        assertEquals(1, merged.size)
        assertEquals("Example", merged.single().name)
        assertTrue(merged.single().isTracker)
        assertEquals(1, categoryCounts(merged)[TrackerCategory.PUSH])
        assertEquals(supplement.componentSignatures, merged.single().componentSignatures)
    }

    @Test fun `catalog parser supports component-only definitions and explicit links`() {
        val parsed = TrackerRegistry.parse("""{"source_name":"Blocker catalog","trackers":[
            {"id":1000001,"exodus_id":1,"name":"Push","categories":["Push"],"is_tracker":false,
            "component_signatures":["com.example.sdk.PushService"]}]}""")
        assertEquals(1, parsed.single().id)
        assertFalse(parsed.single().isTracker)
        assertEquals("Blocker catalog", parsed.single().source)
    }

    @Test fun `equal sized catalogs have distinct content digests`() {
        assertNotEquals(TrackerRegistry.sha256("analytics".toByteArray()), TrackerRegistry.sha256("advertise".toByteArray()))
    }

    @Test fun `DEX matches defined classes and excludes incidental strings and references`() {
        val index = TrackerSignatureIndex(listOf(tracker))
        val evidence = linkedMapOf<Int, MutableSet<String>>()
        val dex = dex(listOf("Ltest/app/Main;", "Lcom/example/sdk/Absent;"), defined = listOf(0))
        assertTrue(DexTrackerReader.scan(dex, index, evidence).complete)
        assertTrue(evidence.isEmpty())
        assertTrue(DexTrackerReader.scan(dex(listOf("Lcom/example/sdk/Present;")), index, evidence).complete)
        assertEquals(setOf(1), evidence.keys)
    }

    @Test fun `package boundary does not match similarly prefixed library`() {
        val evidence = linkedMapOf<Int, MutableSet<String>>()
        DexTrackerReader.scan(dex(listOf("Lcom/example/sdkextra/Other;")), TrackerSignatureIndex(listOf(tracker)), evidence)
        assertTrue(evidence.isEmpty())
    }

    @Test fun `known component class matches without broad package prefix`() {
        val component = tracker.copy(signatures = emptyList(), componentSignatures = listOf("com.example.sdk.PushService"))
        val evidence = linkedMapOf<Int, MutableSet<String>>()
        DexTrackerReader.scan(dex(listOf("Lcom/example/sdk/PushService;")), TrackerSignatureIndex(listOf(component)), evidence)
        assertEquals(setOf(1), evidence.keys)
    }

    @Test fun `malformed DEX offsets never become a clean scan`() {
        val index = TrackerSignatureIndex(listOf(tracker))
        for (offset in listOf(56, 60, 64, 68, 96, 100)) {
            val malformed = dex(listOf("Lcom/example/sdk/Present;"))
            putInt(malformed, offset, -1)
            assertFalse("offset $offset", DexTrackerReader.scan(malformed, index, linkedMapOf()).complete)
        }
        assertFalse(DexTrackerReader.scan(ByteArray(50), index, linkedMapOf()).complete)
    }

    @Test fun `partial DEX retains verified positive matches`() {
        val bytes = dex(listOf("Lcom/example/sdk/Present;", "Ltest/app/Other;"))
        val classOffset = DexTrackerReader.u32(bytes, 100).toInt()
        putInt(bytes, classOffset + 32, Int.MAX_VALUE)
        val evidence = linkedMapOf<Int, MutableSet<String>>()
        val outcome = DexTrackerReader.scan(bytes, TrackerSignatureIndex(listOf(tracker)), evidence)
        assertFalse(outcome.complete)
        assertEquals(1, outcome.classesRead)
        assertEquals(setOf(1), evidence.keys)
    }

    @Test fun `unterminated descriptor and excessive ULEB fail closed`() {
        val index = TrackerSignatureIndex(listOf(tracker))
        val noNull = dex(listOf("Lcom/example/sdk/Present;")).also { it[it.lastIndex] = 1 }
        assertFalse(DexTrackerReader.scan(noNull, index, linkedMapOf()).complete)
        val badUleb = dex(listOf("Lcom/example/sdk/Present;"))
        val dataOffset = DexTrackerReader.u32(badUleb, 112).toInt()
        repeat(5) { badUleb[dataOffset + it] = 0xff.toByte() }
        assertFalse(DexTrackerReader.scan(badUleb, index, linkedMapOf()).complete)
    }

    @Test fun `unsupported DEX containers and wrong byte order are incomplete`() {
        val index = TrackerSignatureIndex(listOf(tracker))
        val container = dex(listOf("Ltest/app/Main;")).also { it[4] = '0'.code.toByte(); it[5] = '4'.code.toByte(); it[6] = '1'.code.toByte() }
        assertFalse(DexTrackerReader.scan(container, index, linkedMapOf()).complete)
        val reversed = dex(listOf("Ltest/app/Main;")).also { putInt(it, 40, 0x78563412) }
        assertFalse(DexTrackerReader.scan(reversed, index, linkedMapOf()).complete)
    }

    @Test fun `evidence is bounded per SDK`() {
        val evidence = linkedMapOf<Int, MutableSet<String>>()
        val index = TrackerSignatureIndex(listOf(tracker))
        repeat(100) { index.matchComponent("com.example.sdk.Class$it", evidence) }
        assertEquals(TrackerSignatureIndex.MAX_EVIDENCE_PER_TRACKER, evidence.getValue(1).size)
    }

    @Test fun `actual stream size is bounded independent of declared size`() {
        assertNull(ByteArrayInputStream(ByteArray(65)).readBytesBounded(64))
        assertEquals(64, ByteArrayInputStream(ByteArray(64)).readBytesBounded(64)?.size)
        assertEquals(0, ByteArrayInputStream(ByteArray(0)).readBytesBounded(0)?.size)
    }

    @Test fun `bounded file-backed DEX preserves matches and rejects oversized input`() {
        val directory = Files.createTempDirectory("tracker-dex-test").toFile()
        try {
            val bytes = dex(listOf("Lcom/example/sdk/Present;"))
            val index = TrackerSignatureIndex(listOf(tracker))
            val expected = linkedMapOf<Int, MutableSet<String>>()
            val actual = linkedMapOf<Int, MutableSet<String>>()
            val outcome = DexTrackerReader.scan(bytes, index, expected)
            assertEquals(outcome, ByteArrayInputStream(bytes).withBoundedDexBuffer(directory, bytes.size) {
                DexTrackerReader.scan(it, index, actual)
            })
            assertEquals(expected, actual)
            assertNull(ByteArrayInputStream(bytes).withBoundedDexBuffer(directory, bytes.size - 1) {
                error("Oversized input must never reach the parser")
            })
            assertTrue(directory.list().orEmpty().isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun `cache invalidates user version install database paths and APK content`() {
        assertTrue(fingerprint.reusableFor(fingerprint.copy()))
        val changed = listOf(
            fingerprint.copy(userId = 10), fingerprint.copy(uid = 10124), fingerprint.copy(versionCode = 2),
            fingerprint.copy(firstInstallTime = 101), fingerprint.copy(lastUpdateTime = 201),
            fingerprint.copy(databaseStamp = "new-db"), fingerprint.copy(apks = listOf(apk.copy(path = "/other/base.apk"))),
            fingerprint.copy(apks = listOf(apk.copy(contentStamp = "same-size-new-content"))),
            fingerprint.copy(apks = listOf(apk, apk.copy(path = "/split.apk"))),
        )
        changed.forEach { assertFalse(it.toString(), fingerprint.reusableFor(it)) }
        assertFalse(fingerprint.copy(apks = listOf(apk.copy(readable = false))).reusableFor(fingerprint))
    }

    @Test fun `installation stamp ignores catalog revisions but isolates profiles and reinstalls`() {
        assertEquals(fingerprint.installationStamp(), fingerprint.copy(databaseStamp = "new-db").installationStamp())
        assertNotEquals(fingerprint.installationStamp(), fingerprint.copy(userId = 10).installationStamp())
        assertNotEquals(fingerprint.installationStamp(), fingerprint.copy(firstInstallTime = 101).installationStamp())
        assertNotEquals(fingerprint.installationStamp(), fingerprint.copy(apks = listOf(apk.copy(contentStamp = "new"))).installationStamp())
    }

    @Test fun `update history reports additions and removals only for complete app updates`() {
        val updated = fingerprint.copy(versionCode = 2, lastUpdateTime = 300)
        assertEquals(TrackerChange(setOf(3), setOf(1)), TrackerHistory.changes(fingerprint, setOf(1, 2), updated, setOf(2, 3), true))
        assertEquals(TrackerChange(), TrackerHistory.changes(fingerprint, setOf(1, 2), updated, setOf(2, 3), false))
        assertEquals(TrackerChange(), TrackerHistory.changes(fingerprint, setOf(1, 2), updated.copy(databaseStamp = "new"), setOf(2, 3), true))
        assertEquals(TrackerChange(), TrackerHistory.changes(fingerprint, setOf(1), updated.copy(userId = 10), setOf(3), true))
        assertEquals(TrackerChange(), TrackerHistory.changes(fingerprint, setOf(1), updated.copy(firstInstallTime = 400), setOf(3), true))
    }

    @Test fun `rescan preserves last app update delta while database refresh resets it`() {
        val change = TrackerChange(setOf(2), setOf(3))
        assertEquals(change, TrackerHistory.changes(fingerprint, setOf(1, 2), fingerprint.copy(), setOf(1, 2), true, change))
        assertEquals(TrackerChange(), TrackerHistory.changes(fingerprint, setOf(1, 2), fingerprint.copy(databaseStamp = "new"),
            setOf(1, 2), true, change))
    }

    @Test fun `stored partial result preserves evidence nullable grants and fingerprint`() {
        val result = TrackerScanner.ScanResult.Success(listOf(tracker), complete = false, scannedAt = 99,
            evidence = mapOf(1 to listOf("Manifest: com.example.sdk.Receiver")),
            inspection = PackageInspection(listOf(InspectedComponent("com.example.sdk.Receiver", "receiver", false, true, bootReceiver = true)),
                listOf(InspectedPermission("android.permission.CAMERA", null)), complete = false, uid = 10123))
        val stored = StoredTrackerScan(fingerprint, result)
        val decoded = requireNotNull(StoredTrackerScan.decode(stored.encode(), listOf(tracker)))
        assertFalse(decoded.result.complete)
        assertEquals(fingerprint, decoded.fingerprint)
        assertEquals(result.evidence, decoded.result.evidence)
        val inspection = requireNotNull(decoded.result.inspection)
        assertNull(inspection.permissions.single().granted)
        assertTrue(inspection.components.single().bootReceiver)
        assertEquals(fingerprint.installationStamp(), decoded.result.installationStamp)
        assertNull(StoredTrackerScan.decode("malformed", listOf(tracker)))
    }

    private fun dex(strings: List<String>, defined: List<Int> = strings.indices.toList()): ByteArray {
        val stringOffset = 112
        val typeOffset = stringOffset + strings.size * 4
        val classOffset = typeOffset + strings.size * 4
        var dataOffset = classOffset + defined.size * 32
        val encoded = strings.map { byteArrayOf(it.length.toByte()) + it.toByteArray() + byteArrayOf(0) }
        val bytes = ByteArray(dataOffset + encoded.sumOf { it.size })
        "dex\n035\u0000".toByteArray().copyInto(bytes)
        putInt(bytes, 32, bytes.size); putInt(bytes, 36, 112); putInt(bytes, 40, 0x12345678)
        putInt(bytes, 56, strings.size); putInt(bytes, 60, stringOffset)
        putInt(bytes, 64, strings.size); putInt(bytes, 68, typeOffset)
        putInt(bytes, 96, defined.size); putInt(bytes, 100, classOffset)
        strings.indices.forEach { i ->
            putInt(bytes, stringOffset + i * 4, dataOffset); putInt(bytes, typeOffset + i * 4, i)
            encoded[i].copyInto(bytes, dataOffset); dataOffset += encoded[i].size
        }
        defined.forEachIndexed { i, type -> putInt(bytes, classOffset + i * 32, type) }
        return bytes
    }

    private fun putInt(bytes: ByteArray, offset: Int, value: Int) {
        repeat(4) { bytes[offset + it] = (value ushr (it * 8)).toByte() }
    }
}
