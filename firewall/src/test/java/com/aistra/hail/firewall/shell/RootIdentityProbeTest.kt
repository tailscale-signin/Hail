package com.aistra.hail.firewall.shell

import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootIdentityProbeTest {
    private class Fake(text: String, private val code: Int = 0, private val hang: Boolean = false) : Process() {
        private val source = text.byteInputStream()
        private val stopped = CountDownLatch(1)
        val destroyed get() = stopped.count == 0L
        override fun getInputStream() = source
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getErrorStream() = "".byteInputStream()
        override fun waitFor(): Int {
            if (hang) stopped.await()
            return code
        }
        override fun exitValue() = code
        override fun destroy() = stopped.countDown()
    }

    @Test fun requiresAnUnambiguousRootUidAndSuccessfulExit() {
        val good = Fake("uid=0(root) gid=0(root) groups=0(root)\n")
        assertTrue(RootShellExecutor.probeIdentity(good, 2000))
        assertTrue(good.destroyed)
        for (bad in listOf(Fake("uid=0", 1), Fake("uid=2000(shell) gid=0"), Fake("uid=01"),
            Fake("uid=0\nuid=2000"), Fake("uid=0 uid=2000"), Fake("uid=0 " + "x".repeat(5000)), Fake(""))) {
            assertFalse(RootShellExecutor.probeIdentity(bad, 2000))
            assertTrue(bad.destroyed)
        }
    }

    @Test(timeout = 2000) fun aStalledExitIsDeniedAndCleanedUp() {
        val stalled = Fake("uid=0(root)", hang = true)
        assertFalse(RootShellExecutor.probeIdentity(stalled, 50))
        assertTrue(stalled.destroyed)
    }
}
