package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class FirewallRuleBatchReplyTest {
    private val targets = listOf(10001 to 9, 10002 to 12)
    @Test fun mixedPerTargetResultsKeepTheirIdentity() {
        val result = FirewallRuleBatchReply.decode("OK 9:10001 2;Error 12:10002 external conflict", targets)
        assertEquals(2, result[0].getOrNull())
        assertEquals("external conflict", result[1].exceptionOrNull()?.message)
    }
    @Test fun reorderedTruncatedOrMalformedRepliesCannotBeSuccess() {
        for (reply in listOf("OK 12:10002 2;OK 9:10001 0", "OK 9:10001 2", "OK 9:10001 7;OK 12:10002 nope", "", null)) {
            assertTrue(FirewallRuleBatchReply.decode(reply, targets).all { it.isFailure })
            assertTrue(FirewallRuleBatchReply.decode(reply, targets).all { it.exceptionOrNull()?.message.orEmpty().contains("UNCERTAIN") })
        }
    }
}
