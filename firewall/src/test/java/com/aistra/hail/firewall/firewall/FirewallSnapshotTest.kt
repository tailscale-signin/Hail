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
}
