package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundTaskProbeTest {
    @Test fun malformedForegroundIdentityIsUnknown() {
        assertNull(ForegroundTaskProbe.parse("Error (code 2): no visible task"))
        assertNull(ForegroundTaskProbe.parse("-1:com.a"))
        assertNull(ForegroundTaskProbe.parse("0:com.a;anything"))
        assertEquals("10:com.a", ForegroundTaskProbe.parse("10:com.a"))
        assertEquals("com.a", ForegroundTaskProbe.parse("0:com.a"))
        assertEquals("android", ForegroundTaskProbe.parse("0:android"))
        assertNull(ForegroundTaskProbe.parse("0:unknown"))
    }
}
