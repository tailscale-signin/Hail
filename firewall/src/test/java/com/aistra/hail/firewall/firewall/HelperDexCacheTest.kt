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

    @Test fun warmCommandsReuseVerifiedArtifactWithoutReadingAsset() {
        var reads = 0
        val read = { reads++; byteArrayOf(1, 2, 3) }
        val file = HelperDexCache.resolve(temporary.root, "apk-v1", read)
        repeat(20) { assertEquals(file, HelperDexCache.resolve(temporary.root, "apk-v1", read)) }
        assertEquals(1, reads)
        HelperDexCache.resolve(temporary.root, "apk-v2", read)
        assertEquals(2, reads)
    }

    @Test fun removedOrReplacedArtifactInvalidatesWarmVerification() {
        var reads = 0
        val read = { reads++; byteArrayOf(4, 5, 6) }
        val file = HelperDexCache.resolve(temporary.root, "apk", read)
        assertTrue(file.delete())
        file.writeBytes(byteArrayOf(0))
        assertArrayEquals(byteArrayOf(4, 5, 6), HelperDexCache.resolve(temporary.root, "apk", read).readBytes())
        assertEquals(2, reads)
        HelperDexCache.invalidate(temporary.root)
        HelperDexCache.resolve(temporary.root, "apk", read)
        assertEquals(3, reads)
    }
}
