package com.aistra.hail.firewall.firewall

import org.junit.Assert.*
import org.junit.Test

class ForegroundPolicyTest {
    @Test fun abandonedCandidateNeverGetsAnExemption() {
        assertNull(ForegroundPolicy.confirmed("com.a", "com.b", true))
        assertNull(ForegroundPolicy.confirmed("com.a", null, true))
        assertNull(ForegroundPolicy.confirmed("", "", true))
    }

    @Test fun lockOrProfileSwitchCannotRenewAnExemption() {
        assertFalse(ForegroundPolicy.mayRenew("com.a", "com.a", false))
        assertFalse(ForegroundPolicy.mayRenew("com.a", "10:com.a", true))
        assertFalse(ForegroundPolicy.mayRenew(null, "com.a", true))
        assertTrue(ForegroundPolicy.mayRenew("10:com.a", "10:com.a", true))
    }

}
