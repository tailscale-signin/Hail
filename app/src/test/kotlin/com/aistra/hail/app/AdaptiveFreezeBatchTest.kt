package com.aistra.hail.app

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveFreezeBatchTest {
    @Test fun slowBatchShrinksAndFastBatchRecoversWithoutDroppingTargets() {
        val targets = (1..160).map { "app$it" }
        val sizes = mutableListOf<Int>()
        var time = 0L
        val result = FreezeBatch.run(targets, "hail", true, { AppInfo.State.UNFROZEN },
            adaptive = true, nanoTime = { time }) { batch ->
            sizes.add(batch.size)
            time += if (sizes.size == 1) 400_000_000L else 50_000_000L
            batch.toSet()
        }
        assertEquals(listOf(64, 32, 64), sizes)
        assertEquals(targets.toSet(), result.changed)
        assertEquals(16, FreezeBatch.nextBatchLimit(16, 500))
        assertEquals(64, FreezeBatch.nextBatchLimit(64, 5))
    }

    @Test fun singleTargetIsDispatchedOnce() {
        var calls = 0
        val result = FreezeBatch.run(listOf("app"), "hail", false, { AppInfo.State.FROZEN },
            adaptive = true) { batch -> calls++; batch.toSet() }
        assertEquals(1, calls)
        assertEquals(setOf("app"), result.changed)
    }
}
