package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class MultiUserAppsIndexTest {
    @Test fun snapshotCopiesInputsAndIndexesSharedUidsAndProfileCopies() {
        val apps = mutableListOf(
            MultiUserApps.SecondaryApp(10, "example.one", 1010001),
            MultiUserApps.SecondaryApp(10, "example.two", 1010001),
            MultiUserApps.SecondaryApp(11, "example.one", 1110001)
        )
        val users = mutableMapOf(10 to "Work", 11 to "Private")
        val snapshot = MultiUserApps.Snapshot(apps, users)
        apps.clear()
        users.clear()
        assertEquals(3, snapshot.apps.size)
        assertEquals("Work", snapshot.userNames[10])
        assertEquals(1010001, snapshot.keyToUid["10:example.one"])
        assertEquals(listOf("example.one", "example.two"), snapshot.uidToPackages[1010001])
        assertEquals(listOf("10:example.one", "11:example.one"), snapshot.packageToCopies["example.one"])
    }

    @Test fun indexesCannotBeMutatedThroughJavaCollections() {
        val snapshot = MultiUserApps.Snapshot(listOf(MultiUserApps.SecondaryApp(10, "example.one", 1010001)), emptyMap())
        assertThrows(UnsupportedOperationException::class.java) { (snapshot.apps as MutableList<*>).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (snapshot.keyToUid as MutableMap<*, *>).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (snapshot.uidToPackages[1010001] as MutableList<*>).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (snapshot.packageToCopies["example.one"] as MutableList<*>).clear() }
    }
}
