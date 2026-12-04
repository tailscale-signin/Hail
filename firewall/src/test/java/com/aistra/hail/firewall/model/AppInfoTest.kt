package com.aistra.hail.firewall.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppInfoTest {

    @Test
    fun keyIsBarePackageForPrimaryUser() {
        assertEquals("com.foo", AppInfo("Foo", "com.foo").key)
    }

    @Test
    fun keyCarriesUserIdForClones() {
        assertEquals("10:com.foo", AppInfo("Foo", "com.foo", userId = 10).key)
    }

    @Test
    fun explicitSystemUidSelectionDoesNotEnableImplicitWhitelistBlocking() {
        val system = AppInfo("System", "com.system", uid = 1000, isSystem = true)
        assertTrue(system.isSelectableIn(whitelist = false))
        assertFalse(system.isSelectableIn(whitelist = true))
        assertFalse(system.copy(uid = 999).isSelectableIn(whitelist = false))
        assertTrue(system.copy(uid = 10123).isSelectableIn(whitelist = true))
        assertFalse(system.copy(uid = 1001000).isSelectableIn(whitelist = true))
    }

    @Test
    fun uidDefaultsToUnknown() {
        assertEquals(-1, AppInfo("Foo", "com.foo").uid)
    }
}
