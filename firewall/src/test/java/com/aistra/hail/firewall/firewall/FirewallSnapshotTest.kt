package com.aistra.hail.firewall.firewall

import com.aistra.hail.firewall.daemon.SystemDaemon
import org.junit.Assert.*
import org.junit.Test

class FirewallSnapshotTest {
    private fun dump(entries: String, native: Boolean = false, configuration: Int = 2048): String {
        val prefix = if (native) "m" else "s"
        return """
            TrafficController
            BPF map content:
            current ownerMatch configuration: $configuration OEM_DENY_3_MATCH
            ${prefix}UidOwnerMap:
            $entries
            ${prefix}UidPermissionMap:
            10001 INTERNET
        """.trimIndent()
    }

    @Test fun completeMapKeepsDistinctProfilesAndForeignRules() {
        val result = SystemDaemon.normalizeTrafficSnapshot(dump("""
            10001 OEM_DENY_3_MATCH
            1010001 OEM_DENY_3_MATCH PENALTY_BOX_ADMIN_MATCH
            10003 DOZABLE_MATCH
        """.trimIndent()), 35)
        assertEquals(setOf("OK 1", "9:10001", "9:1010001", "12:1010001"), result.split(';').toSet())
    }

    @Test fun nativeAndroid13MapRecognizesLegacyMeteredDeny() {
        val result = SystemDaemon.normalizeTrafficSnapshot(dump("10001 PENALTY_BOX_MATCH", native = true, configuration = 0), 33)
        assertEquals("OK 0;12:10001", result)
    }

    @Test fun incompleteOrFailedMapNeverLooksEmpty() {
        assertTrue(SystemDaemon.normalizeTrafficSnapshot("current ownerMatch configuration: 0\nsUidOwnerMap:\n", 35).startsWith("Error"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(dump("Map dump end with error: permission denied"), 35).startsWith("Error"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(dump("Entry is deleted while dumping, iterating from first entry"), 35).startsWith("Error"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot("permission denied", 35).startsWith("Error"))
    }

    @Test fun emptyCompleteMapIsDifferentFromMissingMap() {
        assertEquals("OK 0", SystemDaemon.normalizeTrafficSnapshot(dump("", configuration = 0), 35))
    }

    @Test fun textualPermissionAndTimeoutNeverLookLikeEmptyMap() {
        val denied = SystemDaemon.normalizeTrafficSnapshot(
            "Permission Denial: can't dump ConnectivityService from uid=12345", 36)
        assertTrue(denied.contains("[SNAPSHOT_PERMISSION]"))
        assertFalse(denied.contains("12345"))
        val timeout = SystemDaemon.normalizeTrafficSnapshot(
            dump("", configuration = 0) + "\n*** SERVICE 'connectivity' DUMP TIMEOUT (5s) ***", 36)
        // Different dumpsys versions spell the timeout marker differently.
        assertTrue(timeout.contains("[SNAPSHOT_TIMEOUT]"))
    }

    @Test fun ambiguousAndMixedMapSectionsAreRefused() {
        val complete = dump("10001 OEM_DENY_3_MATCH")
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(complete + "\n" + complete, 36).startsWith("Error"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(
            complete.replace("sUidPermissionMap:", "mUidPermissionMap:"), 36).startsWith("Error"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(
            dump("10001 DOZABLE_MATCH\n10001 OEM_DENY_3_MATCH"), 36).contains("[SNAPSHOT_MAP_CHANGED]"))
    }

    @Test fun exactFlagsAndInterfaceSuffixesAreHandled() {
        val valid = dump("10001 IIF_MATCH OEM_DENY_3_MATCH 7\n10002 NO_MATCH")
        assertEquals("OK 1;9:10001", SystemDaemon.normalizeTrafficSnapshot(valid, 36))
        assertEquals("OK 1;9:10001", SystemDaemon.normalizeTrafficSnapshot(
            dump("10001 IIF_MATCH OEM_DENY_3_MATCH wlan0", native = true), 33))
        for (row in listOf("10001 Unknown match: 32768", "10001 OEM_DENY_3_MATCH_FAKE",
            "10001 UNRECOGNIZED_MATCH", "10001 NO_MATCH OEM_DENY_3_MATCH")) {
            assertTrue(row, SystemDaemon.normalizeTrafficSnapshot(dump(row), 36).startsWith("Error"))
        }
    }

    @Test fun documentedJavaResidualBitsDoNotHideKnownDenies() {
        val snapshot = dump("10001 OEM_DENY_3_MATCH UNKNOWN_MATCH(16384)\n10002 UNKNOWN_MATCH(32768)\n10003 PENALTY_BOX_ADMIN_MATCH UNKNOWN_MATCH(65536)")
            .replace("2048 OEM_DENY_3_MATCH", "18432 OEM_DENY_3_MATCH UNKNOWN_MATCH(16384)")
        assertEquals(setOf("OK 1", "9:10001", "12:10003"),
            SystemDaemon.normalizeTrafficSnapshot(snapshot, 36).split(';').toSet())
        for (token in listOf("UNKNOWN_MATCH(0)", "UNKNOWN_MATCH(2048)", "UNKNOWN_MATCH(8192)",
            "UNKNOWN_MATCH(4294967296)", "UNKNOWN_MATCH(16384) UNKNOWN_MATCH(32768)",
            "NO_MATCH UNKNOWN_MATCH(16384)")) {
            assertTrue(token, SystemDaemon.normalizeTrafficSnapshot(dump("10001 $token"), 36).startsWith("Error"))
        }
    }

    @Test fun unfamiliarNamedOemFlagRequiresReadbackAndPreservesForeignRules() {
        val snapshot = dump("10001 OEM_VENDOR_MATCH\n10002 OEM_DENY_3_MATCH OEM_VENDOR_MATCH\n10003 DOZABLE_MATCH")
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 36).contains("[SNAPSHOT_MAP_FLAGS]"))
        val calls = mutableListOf<Pair<Int, Int>>()
        val result = SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { chain, uid ->
            calls.add(chain to uid)
            if (chain == 9 || uid == 10001) 2 else 0
        }
        assertEquals(setOf("OK 1", "9:10001", "9:10002", "12:10001"), result.split(';').toSet())
        assertEquals(listOf(9 to 10001, 12 to 10001, 9 to 10002, 12 to 10002), calls)
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { _, _ -> 0 }.contains("[SNAPSHOT_MAP_READBACK]"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { _, _ -> throw SecurityException("private-data") }
            .let { it.contains("[SNAPSHOT_MAP_READBACK]") && !it.contains("private-data") })
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 34) { _, _ -> error("must not query") }.startsWith("Error"))
    }

    @Test fun nativeUnknownSummaryCannotBeTreatedAsEmpty() {
        val snapshot = dump("10001 Unknown match: 16384\n10002", native = true)
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 36).startsWith("Error"))
        assertEquals("OK 1;9:10001", SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { chain, uid ->
            if (chain == 9 && uid == 10001) 2 else 0
        })
    }

    @Test fun malformedOrIncompleteMapNeverInvokesReadback() {
        val valid = dump("10001 OEM_VENDOR_MATCH")
        val malformed = listOf(
            valid.replace("sUidPermissionMap:", "mUidPermissionMap:"),
            valid.substringBefore("sUidPermissionMap:"),
            dump("10001 OEM_VENDOR_MATCH\n10001 DOZABLE_MATCH"),
            dump("not-a-uid OEM_VENDOR_MATCH"),
            dump("10001 IIF_MATCH OEM_DENY_3_MATCH_FAKE"),
            dump("10001 OEM_VENDOR_MATCH\nMap dump end with error: interrupted")
        )
        for (input in malformed) {
            var calls = 0
            val result = SystemDaemon.normalizeTrafficSnapshot(input, 36) { _, _ -> calls++; 0 }
            assertTrue(result, result.startsWith("Error"))
            assertEquals("Incomplete input must be refused before querying UIDs", 0, calls)
        }
    }

    @Test fun alternativeUidRowsAndMissingFlagsRequireLiveReadback() {
        val snapshot = dump("""
            UID | FLAGS
            uid=10001, rule=0x800
            UID: 1010001 PENALTY_BOX_ADMIN_MATCH
            10003: OEM_VENDOR_MATCH
            10004
            10005 | NO_MATCH
        """.trimIndent())
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 36).contains("[SNAPSHOT_ROW_READBACK_REQUIRED]"))
        val calls = mutableListOf<Pair<Int, Int>>()
        val result = SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { chain, uid ->
            calls.add(chain to uid)
            when {
                chain == 9 && uid in listOf(10001, 10003, 10004) -> 2
                chain == 12 && uid == 1010001 -> 2
                else -> 0
            }
        }
        assertEquals(setOf("OK 1", "9:10001", "12:1010001", "9:10003", "9:10004"), result.split(';').toSet())
        assertEquals(listOf(10001, 1010001, 10003, 10004, 10005).flatMap { listOf(9 to it, 12 to it) }, calls)
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 34) { _, _ -> error("pre-35 must not read") }.startsWith("Error"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(dump("10001"), 36).contains("[SNAPSHOT_ROW_EMPTY_PAYLOAD]"))
    }

    @Test fun numericMaskAndExplicitNoMatchMustAgreeWithReadback() {
        val snapshot = dump("uid: 10001 rule=10240, iif=0")
        assertEquals(setOf("OK 1", "9:10001", "12:10001"),
            SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { _, _ -> 2 }.split(';').toSet())
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { chain, _ -> if (chain == 9) 2 else 0 }
            .contains("[SNAPSHOT_MAP_READBACK]"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(dump("10001: NO_MATCH"), 36) { _, _ -> 2 }
            .contains("[SNAPSHOT_MAP_READBACK]"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(dump("uid=10001 rule=0"), 36) { _, _ -> 2 }
            .contains("[SNAPSHOT_MAP_READBACK]"))
        assertEquals("OK 1", SystemDaemon.normalizeTrafficSnapshot(dump("uid=10001 rule=0"), 36) { _, _ -> 0 })
    }

    @Test fun malformedAlternateRowsAndHeadersNeverCausePartialReadback() {
        val malformed = listOf(
            "UID FLAGS",
            "UID FLAGS\nUID RULE\n10001 NO_MATCH",
            "uid=10001 OEM_VENDOR_MATCH\nUID FLAGS",
            "uid=10001 OEM_VENDOR_MATCH\n10001: NO_MATCH",
            "uid=10001 OEM_VENDOR_MATCH\nuid=10002, uid=10003",
            "uid=10001 OEM_VENDOR_MATCH\nuid=4294967295 rule=0",
            "uid=10001 OEM_VENDOR_MATCH\nuid=10002 rule=4294967296",
            "uid=10001 OEM_VENDOR_MATCH\nuid=10002 rule=0, iif=7",
            "uid=10001 OEM_VENDOR_MATCH\nunrecognized private row",
            "uid=10001 OEM_VENDOR_MATCH\nMap dump end with error: interrupted"
        ).map { dump(it) } + dump("uid=10001 OEM_VENDOR_MATCH").substringBefore("sUidPermissionMap:")
        for (input in malformed) {
            var calls = 0
            val result = SystemDaemon.normalizeTrafficSnapshot(input, 36) { _, _ -> calls++; 0 }
            assertTrue(result, result.startsWith("Error"))
            assertEquals("Reject the entire capture before querying any UID", 0, calls)
            assertFalse(result.contains("private row"))
        }
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(dump("private row"), 36).contains("[SNAPSHOT_ROW_UID_SYNTAX]"))
    }

    @Test fun explicitKeyValueAndHexLayoutsRequireCompleteVerifiedReadback() {
        val snapshot = dump("""
            key=10001, value={iif=0, rule=2048}
            [0x2712]: {rule=8192, iif=0}
            uid[10003] -> OEM_DENY_3_MATCH
            uid=0x2714: NO_MATCH
            key: 10005 value: OEM_VENDOR_MATCH
            10006 DOZABLE_MATCH
        """.trimIndent())
        var reads = 0
        val result = SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { chain, uid ->
            reads++
            when {
                chain == 9 && uid in listOf(10001, 10003, 10005) -> 2
                chain == 12 && uid == 10002 -> 2
                else -> 0
            }
        }
        assertEquals(setOf("OK 1", "9:10001", "12:10002", "9:10003", "9:10005"), result.split(';').toSet())
        assertEquals(10, reads)
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 36).contains("[SNAPSHOT_ROW_READBACK_REQUIRED]"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(snapshot, 34) { _, _ -> error("must not read") }.startsWith("Error"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(dump("key=10001, value={iif=0, rule=2048}"), 36) { _, _ -> 0 }
            .contains("[SNAPSHOT_MAP_READBACK]"))
    }

    @Test fun unknownRowsRemainRefusedAndOnlyFixedShapeCodesEscape() {
        val prefix = "key=10001, value={iif=0, rule=2048}\n"
        val invalid = listOf(
            "key=10002 value={iif=0, rule=2048, rule=0}",
            "key=10002 value={iif=0, rule=4294967296}",
            "uid=0xffffffff: NO_MATCH",
            "[10001]: NO_MATCH",
            "[10002] -> 10003 OEM_DENY_3_MATCH",
            "key=10002 value={iif=7, rule=0}",
            "private.package.name=12345",
            "sUnexpectedMap:",
            "-1 OEM_DENY_3_MATCH"
        )
        for (line in invalid) {
            var calls = 0
            val result = SystemDaemon.normalizeTrafficSnapshot(dump(prefix + line), 36) { _, _ -> calls++; 0 }
            assertTrue(result, result.startsWith("Error"))
            assertEquals(0, calls)
            assertFalse(result.contains("private.package.name"))
            assertFalse(result.contains("12345"))
        }
        val shapes = mapOf(
            "key broken" to "KEY", "uid broken" to "LABEL", "[private]" to "BRACKET",
            "0xprivate" to "HEX", "-1 BAD" to "SIGNED", "10001,10002 BAD" to "NUMERIC",
            "sUnexpectedMap:" to "MAP_HEADER", "u0a123 BAD" to "ANDROID_NAME",
            "private.package.name 12345" to "OTHER"
        )
        for ((line, shape) in shapes) {
            val result = SystemDaemon.normalizeTrafficSnapshot(dump(line), 36)
            assertTrue(result, result.contains("[SNAPSHOT_UID_SHAPE_$shape]"))
            assertTrue(result.contains("[SNAPSHOT_ROW_UID_SYNTAX]"))
        }
    }

    @Test fun documentedPeerMapsCanEndAnIndentedOwnerInventory() {
        val snapshot = "current ownerMatch configuration: 2048 OEM_DENY_3_MATCH\n" +
            "  sUidOwnerMap:\n   10001 OEM_DENY_3_MATCH\n   1010001 OEM_VENDOR_MATCH\n" +
            "  sIngressDiscardMap:\n   [not-an-owner-row]: interface data\n" +
            "  sLocalNetAccessMap (default is true meaning global):\n   10099: 1\n"
        val calls = mutableListOf<Pair<Int, Int>>()
        assertEquals(setOf("OK 1", "9:10001", "12:1010001"),
            SystemDaemon.normalizeTrafficSnapshot(snapshot, 36) { chain, uid ->
                calls.add(chain to uid)
                if (chain == 12 && uid == 1010001) 2 else 0
            }.split(';').toSet())
        assertEquals(listOf(9 to 1010001, 12 to 1010001), calls)
        assertEquals("OK 1;9:10001", SystemDaemon.normalizeTrafficSnapshot(
            "current ownerMatch configuration: 2048 OEM_DENY_3_MATCH\nsUidOwnerMap :\n10001 OEM_DENY_3_MATCH\nsUidPermissionMap :\n", 36))
    }

    @Test fun unfamiliarPeerNeedsIndependentSiblingCorroboration() {
        val start = "current ownerMatch configuration: 2048 OEM_DENY_3_MATCH\n" +
            "  sUidOwnerMap:\n   10001 OEM_VENDOR_MATCH\n"
        val peer = "  sVendorExtraMap:\n   private peer payload\n"
        val good = start + peer + "  sUidPermissionMap:\n   10002 INTERNET\n"
        assertEquals("OK 1;9:10001", SystemDaemon.normalizeTrafficSnapshot(good, 36) { chain, _ ->
            if (chain == 9) 2 else 0
        })
        val invalid = listOf(
            start + peer,
            start + "   sIngressDiscardMap:\n  sUidPermissionMap:\n",
            start.replace("   10001", "  10001") + "  sIngressDiscardMap:\n",
            start + "  mIngressDiscardMap:\n",
            start + "  sVendorUidOwnerMap:\n  sUidPermissionMap:\n",
            start + peer + "  unexpected flat row\n  sUidPermissionMap:\n",
            start + peer + "   10002 OEM_DENY_3_MATCH\n  sUidPermissionMap:\n",
            start + "  sIngressDiscardMap:\n  10002 OEM_DENY_3_MATCH\n",
            start + peer + "  sUidOwnerMap:\n  sUidPermissionMap:\n",
            start + peer + "   Map dump end with error: interrupted\n  sUidPermissionMap:\n"
        )
        for (dump in invalid) {
            var reads = 0
            val error = SystemDaemon.normalizeTrafficSnapshot(dump, 36) { _, _ -> reads++; 0 }
            assertTrue(error, error.startsWith("Error"))
            assertEquals("No readback before complete framing", 0, reads)
            assertFalse(error.contains("private peer payload"))
        }
    }

    @Test fun mapReadFailureIsDifferentFromMissingMap() {
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(
            dump("Map dump end with error: permission denied"), 36).contains("[SNAPSHOT_PERMISSION]"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(
            dump("Entry is deleted while dumping, iterating from first entry"), 36).contains("[SNAPSHOT_MAP_CHANGED]"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(
            "current ownerMatch configuration: 0\nsUidOwnerMap:", 36).contains("[SNAPSHOT_MAP_MISSING]"))
        assertTrue(SystemDaemon.normalizeTrafficSnapshot(
            "Failed to read ownerMatch configuration: denied", 36).contains("[SNAPSHOT_CONFIG_READ]"))
    }
}
