package com.aistra.hail.firewall.firewall

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FirewallJournalCodecTest {
    private fun raw(boot: Int = 5): JSONObject = JSONObject().put("boot", boot).put("chainOwned", true)
        .put("rules", JSONArray().put(JSONObject().put("uid", 10001).put("chain", 9).put("baseline", 0)
            .put("last", 2).put("pending", 0).put("leased", true).put("keys", JSONArray(listOf("example.app", "example.sibling")))))

    @Test fun migrationPreservesPendingAndSharedUidOwnership() {
        val migrated = FirewallJournalCodec.legacy(raw().toString(), 5)
        assertTrue(migrated.chainOwned)
        assertEquals(FirewallOwnership.Record(0, 2, 0, true, setOf("example.app", "example.sibling")), migrated.records[10001 to 9])
    }
    @Test fun priorBootStateDoesNotClaimCurrentKernelOwnership() {
        val migrated = FirewallJournalCodec.legacy(raw(4).toString(), 5)
        assertFalse(migrated.chainOwned)
        assertTrue(migrated.records.isEmpty())
    }
    @Test fun corruptOrDuplicateLegacyStateNeverBecomesAnEmptyJournal() {
        assertThrows(Exception::class.java) { FirewallJournalCodec.legacy("broken", 5) }
        val duplicate = raw().apply { getJSONArray("rules").put(getJSONArray("rules").getJSONObject(0)) }
        assertThrows(IllegalStateException::class.java) { FirewallJournalCodec.legacy(duplicate.toString(), 5) }
        val invalid = raw().apply { getJSONArray("rules").getJSONObject(0).put("pending", 99) }
        assertThrows(IllegalStateException::class.java) { FirewallJournalCodec.legacy(invalid.toString(), 5) }
    }
}
