package com.aistra.hail.utils

import com.aistra.hail.shizuku.BoundedCommandRunner
import com.aistra.hail.shizuku.CommandLimits
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class RootPackageBatchTest {
    private fun marker(batch: RootPackageBatch) = Regex("HAIL_BATCH_[0-9a-f]{32}").find(batch.script)!!.value

    @Test fun oneShellRetainsIndividualFailuresAndOneReadbackInventory() {
        val batch = RootPackageBatch.create(listOf("com.good", "com.refused", "com.last"), 10, "disable", "-d")
        val fakePackageManager = """
            pm() {
                if [ "${'$'}1" = list ]; then
                    printf 'package:com.good\npackage:com.last\n'
                    return 0
                fi
                [ "${'$'}3" = 10 ] || return 9
                if [ "${'$'}4" = com.refused ]; then
                    printf 'Permission denied\n'
                    return 7
                fi
                printf 'Package %s new state: disabled\n' "${'$'}4"
            }
        """.trimIndent()
        val result = BoundedCommandRunner().execute(listOf("/bin/sh", "-c", fakePackageManager + "\n" + batch.script),
            2_000, AtomicBoolean(false))
        assertEquals(0, result.exitCode)
        assertFalse(result.truncated)
        val parsed = batch.parse(result.output)
        assertTrue(parsed.complete)
        assertEquals(listOf(0, 7, 0), parsed.receipts.values.map { it.exitCode })
        assertEquals("Permission denied", parsed.receipts.getValue(1).output)
        assertEquals(setOf("com.good", "com.last"), parsed.inventory)
        assertEquals(1, Regex("pm list packages").findAll(batch.script).count())
    }

    @Test fun incompleteOrCorruptTranscriptsNeverBecomeCompleteResults() {
        val batch = RootPackageBatch.create(listOf("com.example"), 0, "suspend")
        val mark = marker(batch)
        val partial = "$mark:begin:0\naccepted\n$mark:end:0:0\n"
        assertFalse(batch.parse(partial).complete)
        assertFalse(batch.parse("$mark:begin:0\n$mark:end:1:0\n$mark:done:0").complete)
        assertFalse(batch.parse(partial + partial + "$mark:done:0").complete)
        assertFalse(batch.parse(partial + "$mark:done:0\n$mark:done:0").complete)
        assertTrue(batch.parse(partial + "$mark:done:0").complete)
    }

    @Test fun failedOrMissingInventoryCannotVerifyDisable() {
        val batch = RootPackageBatch.create(listOf("com.example"), 0, "disable", "-d")
        val mark = marker(batch)
        val receipt = "$mark:begin:0\n$mark:end:0:0\n"
        for (tail in listOf("$mark:done:0", "$mark:inventory\npackage:com.example\n$mark:done:1")) {
            val parsed = batch.parse(receipt + tail)
            assertFalse(parsed.complete)
            assertNull(parsed.inventory)
        }
    }

    @Test fun allSupportedActionsFitTheBoundedCommandAtMaximumChunkSize() {
        val packages = (0 until 64).map { "com." + "a".repeat(248) + it.toString().padStart(3, '0') }
        for (action in listOf("disable", "enable", "hide", "unhide", "suspend", "unsuspend", "force-stop")) {
            val batch = RootPackageBatch.create(packages, Int.MAX_VALUE, action, "-d")
            CommandLimits.validate(listOf("su", "-c", batch.script))
            val guarded = RootPackageBatch.create(packages.take(32), Int.MAX_VALUE, action, "-d",
                "/data/user/0/com.aistra.hail/cache/hail-root-batch-1234567890.active")
            CommandLimits.validate(listOf("su", "-c", guarded.script))
        }
    }

    @Test fun cancelledRootChildCannotContinueToTheNextPackage() {
        val permit = File.createTempFile("hail-batch-test-", ".active")
        try {
            val batch = RootPackageBatch.create(listOf("com.first", "com.never"), 0, "disable",
                cancellationPath = permit.absolutePath)
            // Model cancellation while an already-submitted pm command finishes.
            val fakePackageManager = "pm() { printf '%s\\n' \"${'$'}4\"; rm '" + permit.absolutePath + "'; }\n"
            val result = BoundedCommandRunner().execute(listOf("/bin/sh", "-c", fakePackageManager + batch.script),
                2_000, AtomicBoolean(false))
            assertEquals(130, result.exitCode)
            assertTrue(result.output.contains("com.first"))
            assertFalse(result.output.contains("com.never"))
            assertFalse(batch.parse(result.output).complete)
        } finally { permit.delete() }
    }

    @Test fun invalidIdentitiesAndShellInputsAreRejectedBeforeExecution() {
        for (packages in listOf(emptyList(), listOf("com.ok", "com.ok"), listOf("com.x; id"),
            listOf("com.x\nother"), listOf("com.'bad"), List(65) { "com.app$it" })) {
            assertThrows(IllegalArgumentException::class.java) { RootPackageBatch.create(packages, 0, "disable") }
        }
        assertThrows(IllegalArgumentException::class.java) { RootPackageBatch.create(listOf("com.ok"), -1, "disable") }
        assertThrows(IllegalArgumentException::class.java) { RootPackageBatch.create(listOf("com.ok"), 0, "disable; id") }
    }
}
