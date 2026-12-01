package com.aistra.hail.firewall.shell

import org.junit.Assert.*
import org.junit.Test

class RootCommandExchangeTest {
    @Test fun timeoutNeverResendsOriginalMutation() {
        val sent = mutableListOf<String>()
        val replies = mutableListOf<String?>(null, null, "OK", "false")
        val exchange = RootCommandExchange({ sent.add(it) }, { replies.removeAt(0) })
        assertTrue(RootCommandExchange.isUncertain(exchange.execute("fw-chain 1")))
        assertTrue(RootCommandExchange.isUncertain(exchange.execute("fw-chain-get")))
        assertEquals(listOf("fw-chain 1"), sent)
        assertEquals("false", exchange.execute("fw-chain-get"))
        assertEquals(listOf("fw-chain 1", "fw-chain-get"), sent)
    }

    @Test fun uncertainWritePreventsFurtherDispatch() {
        var attempts = 0
        val exchange = RootCommandExchange({ attempts++; throw java.io.IOException("partial write") }, { "OK" })
        assertTrue(RootCommandExchange.isUncertain(exchange.execute("fw-chain 1")))
        assertTrue(RootCommandExchange.isUncertain(exchange.execute("fw-chain-get")))
        assertEquals(1, attempts)
    }

    @Test fun explicitBackendFailureIsReturnedWithoutRetry() {
        var attempts = 0
        val exchange = RootCommandExchange({ attempts++ }, { "Error: permission denied" })
        assertEquals("Error: permission denied", exchange.execute("fw-snapshot"))
        assertEquals(1, attempts)
    }

    @Test fun interruptedReceiveLeavesPreviousRequestOutstanding() {
        val sent = mutableListOf<String>()
        var reads = 0
        val exchange = RootCommandExchange({ sent.add(it) }, {
            when (++reads) {
                1 -> throw InterruptedException("test")
                2 -> null
                3 -> "OK"
                else -> "false"
            }
        })
        assertTrue(runCatching { exchange.execute("fw-chain 1") }.exceptionOrNull() is InterruptedException)
        assertTrue(RootCommandExchange.isUncertain(exchange.execute("fw-chain-get")))
        assertEquals(listOf("fw-chain 1"), sent)
        assertEquals("false", exchange.execute("fw-chain-get"))
        assertEquals(listOf("fw-chain 1", "fw-chain-get"), sent)
    }
}
