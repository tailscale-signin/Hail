package com.aistra.hail.firewall.firewall

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class HelperDexCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun changingBytesChangesIdentityWithoutReplacingLegacyFile() {
        val directory = temporary.root
        val legacy = File(directory, "daemon.dex").apply { writeText("legacy") }
        val first = HelperDexCache.install(directory, byteArrayOf(1, 2, 3))
        val again = HelperDexCache.install(directory, byteArrayOf(1, 2, 3))
        val second = HelperDexCache.install(directory, byteArrayOf(1, 2, 4))
        assertEquals(first, again)
        assertNotEquals(first, second)
        assertArrayEquals(byteArrayOf(1, 2, 3), first.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 4), second.readBytes())
        assertEquals("legacy", legacy.readText())
    }

    @Test fun corruptedCachedArtifactIsVerifiedAndReplaced() {
        val bytes = byteArrayOf(9, 8, 7)
        val path = HelperDexCache.install(temporary.root, bytes)
        assertTrue(path.setWritable(true))
        path.writeBytes(byteArrayOf(0))
        assertEquals(path, HelperDexCache.install(temporary.root, bytes))
        assertArrayEquals(bytes, path.readBytes())
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyAssetIsRejected() {
        HelperDexCache.install(temporary.root, byteArrayOf())
    }
}
