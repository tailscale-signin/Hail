package com.aistra.hail.utils

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DecisionLogFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun row(number: Int) = "{\"seq\":$number,\"detail\":\"${"x".repeat(18)}\"}\n".toByteArray()

    @Test fun snapshotFlushesNewestRecordsAndKeepsOnlyCompleteOrderedSegments() {
        val directory = temporary.newFolder()
        val files = DecisionLogFiles(directory, segmentBytes = 128, bufferBytes = 1024)
        val records = (1..20).map(::row)
        try {
            records.forEach(files::append)
            val segments = files.snapshot()
            assertEquals(2, segments.size)
            assertTrue(segments.all { it.size <= 128 })
            val retained = segments.flatMap { it.decodeToString().lineSequence().filter(String::isNotEmpty).toList() }
            assertEquals(records.takeLast(retained.size).map { it.decodeToString().trimEnd() }, retained)
            assertEquals(records.last().decodeToString().trimEnd(), retained.last())
            assertTrue(directory.listFiles()!!.filter { it.extension == "jsonl" }.sumOf(File::length) <= 256L)
            assertTrue(files.historyTruncated)
        } finally { files.close() }
    }

    @Test fun stoppingAndRestartingAppendToTheExistingSegment() {
        val directory = temporary.newFolder()
        val first = DecisionLogFiles(directory, 1024)
        first.append(row(1))
        first.close()
        val restarted = DecisionLogFiles(directory, 1024)
        try {
            restarted.append(row(2))
            assertArrayEquals(row(1) + row(2), restarted.snapshot().single())
        } finally { restarted.close() }
    }

    @Test fun clearingClosesTheOldFileBeforeLaterEventsCreateNewHistory() {
        val directory = temporary.newFolder()
        val files = DecisionLogFiles(directory, 128)
        try {
            (1..8).forEach { files.append(row(it)) }
            files.clear()
            assertTrue(files.snapshot().isEmpty())
            files.append(row(9))
            assertArrayEquals(row(9), files.snapshot().single())
            assertEquals(listOf("current.jsonl"), directory.listFiles()!!.map(File::getName))
        } finally { files.close() }
    }

    @Test fun oversizedRecordsCannotBreakRetentionOrEraseEarlierRecords() {
        val files = DecisionLogFiles(temporary.newFolder(), 128)
        try {
            files.append(row(1))
            assertThrows(IOException::class.java) { files.append(ByteArray(129)) }
            files.append(row(2))
            assertArrayEquals(row(1) + row(2), files.snapshot().single())
        } finally { files.close() }
    }

    @Test fun failedRotationPreservesTheCurrentSegment() {
        val directory = temporary.newFolder()
        val files = DecisionLogFiles(directory, row(1).size.toLong())
        try {
            files.append(row(1))
            File(directory, "previous.jsonl").mkdir()
            File(directory, "previous.jsonl/blocker").writeText("occupied")
            assertThrows(IOException::class.java) { files.append(row(2)) }
            assertArrayEquals(row(1), File(directory, "current.jsonl").readBytes())
            assertFalse(files.historyTruncated)
        } finally { files.close() }
    }

    @Test fun truncationIsMarkedOnlyAfterHistoryIsDiscardedAndSurvivesRestart() {
        val directory = temporary.newFolder()
        val files = DecisionLogFiles(directory, row(1).size.toLong())
        files.append(row(1))
        files.append(row(2))
        assertFalse(files.historyTruncated)
        files.append(row(3))
        assertTrue(files.historyTruncated)
        files.close()
        val restarted = DecisionLogFiles(directory, row(1).size.toLong())
        try {
            assertTrue(restarted.historyTruncated)
            assertArrayEquals(row(2) + row(3), restarted.snapshot().reduce(ByteArray::plus))
            restarted.clear()
            assertFalse(restarted.historyTruncated)
            assertTrue(restarted.snapshot().isEmpty())
        } finally { restarted.close() }
    }

    @Test fun compactSummaryOutlivesItsVerboseOperationWithBoundedIndependentStorage() {
        val directory = temporary.newFolder()
        val details = DecisionLogFiles(directory, 128)
        val summaries = DecisionLogFiles(File(directory, "operation-summaries"), 128)
        try {
            details.append(row(1))
            summaries.append(row(1))
            (2..40).forEach { details.append(row(it)) }
            assertFalse(details.snapshot().any { it.decodeToString().contains("\"seq\":1,") })
            assertArrayEquals(row(1), summaries.snapshot().single())
            (2..40).forEach { summaries.append(row(it)) }
            assertTrue(summaries.snapshot().sumOf { it.size } <= 256)
            assertTrue(summaries.historyTruncated)
        } finally { details.close(); summaries.close() }
    }
}
