package com.aistra.hail.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class BulkFreezePreviewTest {
    @Test fun countsAreDisjointAndSharedUidIsAnIndependentWarning() {
        val ready = BulkFreezePreview.Target("ready", BulkFreezePreview.State.READY, 10100, false)
        val result = BulkFreezePreview.summarize(listOf(ready, ready,
            BulkFreezePreview.Target("frozen", BulkFreezePreview.State.ALREADY_FROZEN, 10100, false),
            BulkFreezePreview.Target("absent", BulkFreezePreview.State.ABSENT, null, false),
            BulkFreezePreview.Target("self", BulkFreezePreview.State.READY, 10101, true)), mapOf(10100 to 2, 10101 to 1))
        assertEquals(BulkFreezePreview.Summary(1, 1, 1, 1, 2), result)
    }
}
