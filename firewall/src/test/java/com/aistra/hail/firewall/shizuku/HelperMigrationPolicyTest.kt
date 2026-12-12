package com.aistra.hail.firewall.shizuku

import com.aistra.hail.firewall.firewall.FirewallRuleBatchReply
import org.junit.Assert.*
import org.junit.Test

class HelperMigrationPolicyTest {
    @Test fun onlyKnownIdleLegacyVersionIsReplaceable() {
        assertTrue(HelperMigrationPolicy.mayReplace(4607, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4708, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4709, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4710, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4711, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4712, false, false))
        assertTrue(HelperMigrationPolicy.mayReplace(4713, false, false))
        for (version in listOf(-1, 0, 1, 4606, HelperMigrationPolicy.CURRENT_VERSION, 4800)) {
            assertFalse(HelperMigrationPolicy.mayReplace(version, false, false))
        }
    }

    @Test fun anyRecoveryOrPriorExposurePreventsReplacement() {
        assertFalse(HelperMigrationPolicy.mayReplace(4607, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4607, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4607, true, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4708, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4708, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4709, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4709, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4710, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4710, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4711, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4711, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4712, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4712, false, true))
        assertFalse(HelperMigrationPolicy.mayReplace(4713, true, false))
        assertFalse(HelperMigrationPolicy.mayReplace(4713, false, true))
    }

    @Test fun capabilitiesAreNegotiatedSeparatelyFromBatchSupport() {
        assertTrue(HelperMigrationPolicy.supportsUidBatches(4709))
        assertFalse(HelperMigrationPolicy.supportsDiagnostics(4709))
        assertTrue(HelperMigrationPolicy.supportsUidBatches(4710))
        assertTrue(HelperMigrationPolicy.supportsDiagnostics(4710))
        assertTrue(HelperMigrationPolicy.supportsUidBatches(4711))
        assertTrue(HelperMigrationPolicy.supportsDiagnostics(4711))
        assertTrue(HelperMigrationPolicy.supportsUidBatches(4712))
        assertTrue(HelperMigrationPolicy.supportsDiagnostics(4712))
        assertTrue(HelperMigrationPolicy.supportsUidBatches(4713))
        assertTrue(HelperMigrationPolicy.supportsDiagnostics(4713))
        assertTrue(HelperMigrationPolicy.supportsUidBatches(HelperMigrationPolicy.CURRENT_VERSION))
        assertTrue(HelperMigrationPolicy.supportsDiagnostics(HelperMigrationPolicy.CURRENT_VERSION))
        for (version in listOf(null, 0, 4607, 4708, 4800)) {
            assertFalse(HelperMigrationPolicy.supportsUidBatches(version))
            assertFalse(HelperMigrationPolicy.supportsDiagnostics(version))
        }
    }

    @Test fun eventOnlyObserverNeverFallsBackToPollingAnOlderHelper() {
        assertTrue(HelperMigrationPolicy.supportsForegroundObserver(4712))
        assertTrue(HelperMigrationPolicy.supportsForegroundObserver(4713))
        assertTrue(HelperMigrationPolicy.supportsForegroundObserver(HelperMigrationPolicy.CURRENT_VERSION))
        for (version in listOf(null, 0, 4607, 4708, 4709, 4710, 4711, 4800)) {
            assertFalse(HelperMigrationPolicy.supportsForegroundObserver(version))
        }
    }

    @Test fun retainedHelpersExplainUnsupportedExplicitSystemUidWithoutReplacingTheFailure() {
        for (version in listOf(4607, 4708, 4709, 4710)) {
            for (uid in listOf(1000, 9999, 1001000, 1009999)) {
                val result = HelperMigrationPolicy.describeUidReply(version, uid,
                    "Error 9:$uid java.lang.IllegalArgumentException: Unsupported system UID")
                val decoded = FirewallRuleBatchReply.decode(result, listOf(uid to 9)).single()
                assertTrue(decoded.isFailure)
                assertTrue(decoded.exceptionOrNull()?.message.orEmpty().contains("[SHIZUKU_HELPER_UPGRADE_REQUIRED]"))
                assertTrue(result.contains("Retained helper $version"))
                assertTrue(result.contains("Recovery records were preserved"))
            }
        }
    }

    @Test fun compatibilityExplanationPreservesSuccessfulAndUnknownReplies() {
        for (version in listOf(null, -1, 0, 4711, 4800)) {
            val reply = "Error 9:1000 failed"
            assertEquals(reply, HelperMigrationPolicy.describeUidReply(version, 1000, reply))
        }
        for (uid in listOf(-1, 0, 999, 10000, 10001, 1000999, 1010000)) {
            val reply = "Error 9:$uid failed"
            assertEquals(reply, HelperMigrationPolicy.describeUidReply(4709, uid, reply))
        }
        for (reply in listOf("OK 9:1000 2", "0", "2", "", "malformed")) {
            assertEquals(reply, HelperMigrationPolicy.describeUidReply(4709, 1000, reply))
        }
    }

    @Test fun anExplainedReplyStillRequiresTheCorrectUidAndChain() {
        val reply = HelperMigrationPolicy.describeUidReply(4709, 1000, "Error 12:1001 Unsupported system UID")
        val result = FirewallRuleBatchReply.decode(reply, listOf(1000 to 9)).single()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("[UID_BATCH_REPLY_UNCERTAIN]"))
    }
}
