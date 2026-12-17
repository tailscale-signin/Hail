package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test

class PrivilegedInventoryTest {
    @Test fun acceptsDirectListWithoutCallingSliceAdapter() {
        assertEquals(listOf("app"), PrivilegedInventory.list(listOf("app")) { error("Not a slice") })
    }
    @Test fun unwrapsLegacySlicesAndRejectsUnknownContainers() {
        assertEquals(listOf("app"), PrivilegedInventory.list(Any()) { listOf("app") })
        assertThrows(IllegalStateException::class.java) { PrivilegedInventory.list(Any()) { "wrong" } }
        assertThrows(IllegalStateException::class.java) { PrivilegedInventory.list(null) { emptyList<Any>() } }
    }
    @Test fun linkageFailureCannotMasqueradeAsEmptyInventory() {
        val error = assertThrows(UnsupportedOperationException::class.java) {
            PrivilegedInventory.call<Unit> { throw NoSuchMethodError("changed API") }
        }
        assertTrue(error.cause is NoSuchMethodError)
    }
}
