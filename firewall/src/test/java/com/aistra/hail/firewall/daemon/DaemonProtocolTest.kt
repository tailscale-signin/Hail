package com.aistra.hail.firewall.daemon

import org.junit.Assert.*
import org.junit.Test

class DaemonProtocolTest {
    @Test fun snapshotDeadlineAllowsHelperCompletion() {
        assertTrue(DaemonProtocol.timeoutMs("fw-snapshot") > 7_000)
        assertTrue(DaemonProtocol.timeoutMs("fw-uid-rules 10001:2") >= 30_000)
    }

    @Test fun onlyKnownReadsMayBeRetriedAfterTransportFailure() {
        for (command in listOf("ping", "fw-snapshot", "fw-chain-get", "fw-uid-get 9:10001", "fw-package-uid 0:example", "fw-daemon-info", "fw-capabilities", "fw-verification-metrics")) {
            assertTrue(DaemonProtocol.isReadOnly(command))
        }
        for (command in listOf("fw-chain 1", "fw-uid-rules 10001:2", "fw-uid-lease anything", "fw-stop-idle", "unknown shell command", "fw-uid-get 9:10001;echo test")) {
            assertFalse(DaemonProtocol.isReadOnly(command))
        }
    }

    @Test fun lifecycleRequiresExactCapabilityAndReceipt() {
        assertTrue(DaemonProtocol.isCurrent("OK HAIL-FIREWALL 2\n"))
        assertTrue(DaemonProtocol.isCurrent("OK HAIL-FIREWALL 3"))
        assertTrue(DaemonProtocol.isCurrent("OK HAIL-FIREWALL 4"))
        assertTrue(DaemonProtocol.supportsUidBatches("OK HAIL-FIREWALL 3"))
        assertTrue(DaemonProtocol.supportsUidBatches("OK HAIL-FIREWALL 4"))
        assertTrue(DaemonProtocol.supportsDiagnostics("OK HAIL-FIREWALL 4"))
        assertFalse(DaemonProtocol.supportsDiagnostics("OK HAIL-FIREWALL 3"))
        assertFalse(DaemonProtocol.supportsUidBatches("OK HAIL-FIREWALL 2"))
        for (reply in listOf("pong", "OK HAIL-FIREWALL 1", "OK HAIL-FIREWALL 5", "Error: Unauthorized", "")) {
            assertFalse(DaemonProtocol.isCurrent(reply))
        }
        assertTrue(DaemonProtocol.stopAccepted("OK STOPPING"))
        assertFalse(DaemonProtocol.stopAccepted("OK"))
        assertTrue(DaemonProtocol.isUncertain("Error: missing reply [LADB_REPLY_UNCERTAIN]"))
    }

    @Test fun idleStopRequiresExactlyOneConnectionAndNoLeases() {
        for (connections in 0..5) for (leases in 0..3) {
            assertEquals(connections == 1 && leases == 0, SystemDaemon.canStopIdle(connections, leases))
        }
    }
}
