package com.aistra.hail.firewall.firewall

import com.aistra.hail.firewall.daemon.SystemDaemon
import org.junit.Assert.*
import org.junit.Test

class UidRuleBatchTest {
    private class Access : SystemDaemon.RuleBatchAccess {
        val values = mutableMapOf<Pair<Int, Int>, Int>()
        val writes = mutableListOf<Pair<Int, Int>>()
        val released = mutableListOf<Pair<Int, Int>>()
        val activeLeases = mutableSetOf<Pair<Int, Int>>()
        val readsAtRelease = mutableListOf<Int>()
        var reads = 0
        var snapshots = 0
        var failAfterWrite = false
        var malformedPostSnapshot = false
        var ignoreWrites = false
        override fun read(chain: Int, uid: Int): Int { reads++; return values[chain to uid] ?: 0 }
        override fun snapshot(): String {
            snapshots++
            if (malformedPostSnapshot && snapshots > 1) return "incomplete"
            return "OK 1" + values.filterValues { it == 2 }.keys.joinToString("") { ";${it.first}:${it.second}" }
        }
        override fun afterVerified(chain: Int, uid: Int) {
            released += chain to uid
            readsAtRelease += reads
            activeLeases.remove(chain to uid)
        }
        override fun write(chain: Int, uid: Int, rule: Int) {
            writes += chain to uid
            if (!ignoreWrites) values[chain to uid] = rule
            if (failAfterWrite) error("reply lost after write")
        }
    }

    @Test fun meteredBatchUsesOneFreshSnapshotPerPhase() {
        val access = Access()
        val uids = IntArray(100) { 10001 + it }
        val chains = IntArray(100) { 12 }
        val result = SystemDaemon.applyUidRuleBatch(33, chains, uids, IntArray(100), IntArray(100) { 2 }, access)
        assertEquals(2, access.snapshots)
        assertEquals(0, access.reads)
        assertEquals(100, access.writes.size)
        assertTrue(result.all { it.startsWith("OK 12:") && it.endsWith(" 2") })
    }

    @Test fun readOnlyBatchSharesSnapshotAndModernApiUsesDirectReadback() {
        val older = Access()
        older.values[12 to 10002] = 2
        assertArrayEquals(arrayOf("OK 12:10001 0", "OK 12:10002 2", "OK 9:10003 0"),
            SystemDaemon.readUidRuleBatch(34, intArrayOf(12, 12, 9), intArrayOf(10001, 10002, 10003), older))
        assertEquals(1, older.snapshots)
        assertEquals(1, older.reads)
        val modern = Access()
        SystemDaemon.readUidRuleBatch(35, intArrayOf(12, 12), intArrayOf(10001, 10002), modern)
        assertEquals(0, modern.snapshots)
        assertEquals(2, modern.reads)
    }

    @Test fun concurrentWriterConflictPreservesThatUidAndVerifiesOtherTargets() {
        val access = Access()
        access.values[9 to 10001] = 2
        access.activeLeases += setOf(9 to 10001, 9 to 10002)
        val result = SystemDaemon.applyUidRuleBatch(35, intArrayOf(9, 9), intArrayOf(10001, 10002),
            intArrayOf(0, 0), intArrayOf(0, 2), access)
        assertTrue(result[0].contains("UID_RULE_CONFLICT"))
        assertEquals("OK 9:10002 2", result[1])
        assertEquals(listOf(9 to 10002), access.writes)
        assertEquals(2, access.values[9 to 10001])
        assertEquals("A conflicted target retains its expiry", setOf(9 to 10001), access.activeLeases)
        assertEquals(listOf(9 to 10002), access.released)
    }

    @Test fun thrownWriteRequiresFreshReadbackRatherThanAnAssumedFailureOrSuccess() {
        val access = Access().apply { failAfterWrite = true }
        access.activeLeases += 9 to 10001
        val result = SystemDaemon.applyUidRuleBatch(35, intArrayOf(9), intArrayOf(10001), intArrayOf(0), intArrayOf(2), access)
        assertArrayEquals(arrayOf("OK 9:10001 2"), result)
        assertTrue(access.activeLeases.isEmpty())
        assertEquals(listOf(2), access.readsAtRelease)
        val ignored = Access().apply { ignoreWrites = true }
        assertTrue(SystemDaemon.applyUidRuleBatch(35, intArrayOf(9), intArrayOf(10001), intArrayOf(0), intArrayOf(2), ignored)
            .single().contains("UID_BATCH_READBACK"))
    }

    @Test fun unreadablePostSnapshotRetainsAnUncertainOutcome() {
        val access = Access().apply { malformedPostSnapshot = true }
        access.activeLeases += 12 to 10001
        val result = SystemDaemon.applyUidRuleBatch(33, intArrayOf(12), intArrayOf(10001), intArrayOf(0), intArrayOf(2), access)
        assertTrue(result.single().contains("UID_RULE_UNCERTAIN"))
        assertTrue("Unverified normal writes must retain helper expiry", 12 to 10001 in access.activeLeases)
    }

    @Test fun idempotentRestoreStillCancelsLeaseAndVerifies() {
        val access = Access()
        access.activeLeases += 9 to 10001
        assertEquals("OK 9:10001 0", SystemDaemon.applyUidRuleBatch(35, intArrayOf(9), intArrayOf(10001), intArrayOf(0), intArrayOf(0), access).single())
        assertEquals(listOf(9 to 10001), access.released)
        assertTrue(access.writes.isEmpty())
        assertEquals(2, access.reads)
        assertEquals("Lease cleanup follows fresh post-readback", listOf(2), access.readsAtRelease)
        assertTrue(access.activeLeases.isEmpty())
    }

    @Test fun failedDenyRetainsTheLeaseThatWillRestoreTemporaryAccess() {
        val access = Access().apply { ignoreWrites = true }
        access.activeLeases += 9 to 10001
        val result = SystemDaemon.applyUidRuleBatch(35, intArrayOf(9), intArrayOf(10001), intArrayOf(0), intArrayOf(2), access)
        assertTrue(result.single().contains("UID_BATCH_READBACK"))
        assertTrue("A failed deny must not strand the previous temporary allow", 9 to 10001 in access.activeLeases)
        assertTrue(access.released.isEmpty())
    }

    @Test fun explicitSystemApplicationRulesUseTheSameVerifiedReadWriteAndRestorePath() {
        val access = Access()
        val uids = intArrayOf(1000, 9999, 1001000, 1009999)
        val chains = intArrayOf(9, 12, 9, 12)
        assertArrayEquals(uids.indices.map { "OK ${chains[it]}:${uids[it]} 0" }.toTypedArray(),
            SystemDaemon.readUidRuleBatch(36, chains, uids, access))
        assertArrayEquals(uids.indices.map { "OK ${chains[it]}:${uids[it]} 2" }.toTypedArray(),
            SystemDaemon.applyUidRuleBatch(36, chains, uids, IntArray(4), IntArray(4) { 2 }, access))
        assertEquals(uids.indices.map { chains[it] to uids[it] }, access.writes)
        assertEquals("Every explicit system UID needs preflight and post-write readback", 12, access.reads)
        assertArrayEquals(uids.indices.map { "OK ${chains[it]}:${uids[it]} 0" }.toTypedArray(),
            SystemDaemon.applyUidRuleBatch(36, chains, uids, IntArray(4) { 2 }, IntArray(4), access))
        assertTrue(access.values.values.all { it == 0 })
        assertEquals(20, access.reads)
    }

    @Test fun explicitSystemMeteredRulesStillRequireFreshSnapshotVerificationOnOlderAndroid() {
        val access = Access()
        assertEquals("OK 12:1000 2", SystemDaemon.applyUidRuleBatch(34, intArrayOf(12), intArrayOf(1000),
            intArrayOf(0), intArrayOf(2), access).single())
        assertEquals(2, access.snapshots)
        assertEquals(0, access.reads)
        assertEquals(listOf(12 to 1000), access.writes)
    }

    @Test fun explicitSystemUidConflictNeverOverwritesAnotherWriter() {
        val access = Access().apply { values[9 to 1000] = 2 }
        val result = SystemDaemon.applyUidRuleBatch(36, intArrayOf(9), intArrayOf(1000),
            intArrayOf(0), intArrayOf(0), access).single()
        assertTrue(result.contains("UID_RULE_CONFLICT"))
        assertEquals(2, access.values[9 to 1000])
        assertTrue(access.writes.isEmpty())
        assertTrue(access.released.isEmpty())
    }

    @Test fun reservedUidsRemainUntouchedAcrossUsers() {
        val access = Access()
        val uids = intArrayOf(0, 999, 1000999, 2000000)
        val result = SystemDaemon.applyUidRuleBatch(36, IntArray(4) { 9 }, uids,
            IntArray(4), IntArray(4) { 2 }, access)
        assertTrue(result.all { it.startsWith("Error ") && it.contains("UID_NOT_BLOCKABLE") })
        assertEquals(0, access.reads)
        assertEquals(0, access.snapshots)
        assertTrue(access.writes.isEmpty())
        assertTrue(access.released.isEmpty())
    }

    @Test fun reservedTargetDoesNotPreventIndependentUserTarget() {
        val access = Access()
        val result = SystemDaemon.applyUidRuleBatch(35, intArrayOf(9, 9), intArrayOf(999, 10001), intArrayOf(0, 0), intArrayOf(2, 2), access)
        assertTrue(result[0].startsWith("Error 9:999 "))
        assertEquals("OK 9:10001 2", result[1])
        assertEquals(listOf(9 to 10001), access.writes)
    }

    @Test fun duplicateOrOversizedBatchIsRejectedBeforeAnyMutation() {
        val access = Access()
        assertThrows(IllegalArgumentException::class.java) {
            SystemDaemon.applyUidRuleBatch(35, intArrayOf(9, 9), intArrayOf(10001, 10001), intArrayOf(0, 0), intArrayOf(2, 2), access)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SystemDaemon.readUidRuleBatch(35, IntArray(129) { 9 }, IntArray(129) { 10001 + it }, access)
        }
        assertEquals(0, access.reads)
        assertTrue(access.writes.isEmpty())
    }
}
