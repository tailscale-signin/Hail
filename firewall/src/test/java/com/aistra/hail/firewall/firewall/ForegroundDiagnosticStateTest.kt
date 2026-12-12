package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundDiagnosticStateTest {
    @Test fun quietObserverDoesNotAdvertiseBrokenForegroundEnforcement() {
        assertEquals("EVENT_OBSERVER_IDLE", ForegroundDiagnosticState.status(true, true, true, -1, false, 6849))
        assertEquals("EVENT_OBSERVER_ACTIVE", ForegroundDiagnosticState.status(true, true, false, -1, false, 1))
    }

    @Test fun freshFallbackCanCoverAStaleOrDisconnectedSubscription() {
        assertEquals("FALLBACK_CURRENT", ForegroundDiagnosticState.status(true, false, true, 6500, true, 6849))
        assertEquals("FALLBACK_CURRENT", ForegroundDiagnosticState.status(false, false, false, 6500, true, 6849))
        assertEquals("FOREGROUND_EVIDENCE_STALE", ForegroundDiagnosticState.status(true, false, true, 1000, true, 6849))
        assertEquals("FOREGROUND_EVIDENCE_STALE", ForegroundDiagnosticState.status(true, false, true, 6500, false, 6849))
    }

    @Test fun futureOrAbsentEvidenceIsNeverFresh() {
        assertNull(ForegroundDiagnosticState.age(-1, 10))
        assertNull(ForegroundDiagnosticState.age(11, 10))
        assertEquals("INACTIVE", ForegroundDiagnosticState.status(false, false, false, 11, true, 10))
    }
}
