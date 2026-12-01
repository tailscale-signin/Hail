package com.aistra.hail.firewall.firewall

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class FirewallBackendReplyTest {
    @Test fun completeSnapshotIncludesOnlyExplicitTargets() {
        val s = FirewallBackendReply.snapshot("OK 1;9:12345;12:12346")
        assertTrue(s.enabled)
        assertEquals(setOf(12345 to 9, 12346 to 12), s.targets)
        assertEquals(emptySet<Pair<Int, Int>>(), FirewallBackendReply.snapshot("OK 0").targets)
    }

    @Test fun malformedSnapshotNeverImpliesEmptyOwnership() {
        for (value in listOf("OK 1;9", "OK 1;99:12345", "OK 1;9:-1", "OK 1;9:2147483648", "OK 1;", "garbage")) {
            assertTrue(value, FirewallBackendReply.capture { FirewallBackendReply.snapshot(value) }.isFailure)
        }
    }

    @Test fun preservesBackendErrorAndStage() {
        val backend = "Error (code 1): java.lang.SecurityException: permission denied"
        val s = FirewallBackendReply.capture { FirewallBackendReply.snapshot(backend) }
        assertTrue(FirewallBackendReply.detail(s.exceptionOrNull()!!).contains(backend))
        val a = FirewallBackendReply.capture { FirewallBackendReply.acknowledgement(backend, "Firewall chain enable/readback") }
        assertEquals("Firewall chain enable/readback: $backend", FirewallBackendReply.detail(a.exceptionOrNull()!!))
    }

    @Test fun separateReceiptsCannotOverwriteOneAnother() {
        val first = FirewallBackendReply.capture<String> { throw SecurityException("permission denied") }
        val second = FirewallBackendReply.capture { FirewallBackendReply.chainState("true") }
        assertTrue(second.getOrThrow())
        assertEquals("permission denied", FirewallBackendReply.detail(first.exceptionOrNull()!!))
    }

    @Test fun nullAndUnknownRepliesAreFailuresWithoutLeakingSnapshotRows() {
        val missing = FirewallBackendReply.capture { FirewallBackendReply.requireText(null, "SHIZUKU fw-snapshot") }
        assertEquals("SHIZUKU fw-snapshot: helper returned no result", FirewallBackendReply.detail(missing.exceptionOrNull()!!))
        val invalid = FirewallBackendReply.capture { FirewallBackendReply.snapshot("OK 1;9:12345:private") }
        assertFalse(FirewallBackendReply.detail(invalid.exceptionOrNull()!!).contains("12345"))
        assertTrue(FirewallBackendReply.capture { FirewallBackendReply.rule("1") }.isFailure)
        assertTrue(FirewallBackendReply.capture { FirewallBackendReply.acknowledgement("true", "enable") }.isFailure)
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotConvertedIntoBackendFailure() {
        FirewallBackendReply.capture<Unit> { throw CancellationException("cancelled") }
    }

    @Test fun existingOwnershipProtectionRemainsConservative() {
        assertNotNull(FirewallOwnership.error(null, 2, 0))
        assertNotNull(FirewallOwnership.error(null, 2, 2))
        assertTrue(FirewallOwnership.Record(0, 0, pending = 2).accepts(2))
        assertEquals(2, FirewallOwnership.mergedRule(listOf(0, 2)))
    }
}
