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
            assertTrue(directory.listFiles()!!.sumOf(File::length) <= 256L)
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
        } finally { files.close() }
    }
}
