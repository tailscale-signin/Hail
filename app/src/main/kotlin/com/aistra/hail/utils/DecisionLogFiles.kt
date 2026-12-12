package com.aistra.hail.utils

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Accessed only by DecisionLog's writer, including snapshots, rotation and deletion. */
internal class DecisionLogFiles(private val directory: File, private val segmentBytes: Long,
                                private val bufferBytes: Int = 64 * 1024) {
    private val current get() = File(directory, "current.jsonl")
    private val previous get() = File(directory, "previous.jsonl")
    private val truncated get() = File(directory, "history-truncated")
    private var output: BufferedOutputStream? = null
    private var size = 0L
    private var dirty = false

    /** Survives process restart; clearing the history resets it. The first rotation loses no data. */
    val historyTruncated: Boolean get() = truncated.isFile

    fun append(bytes: ByteArray) {
        if (bytes.size > segmentBytes) throw IOException("Debug log event exceeds segment size")
        if (output == null) open()
        if (size + bytes.size > segmentBytes) {
            close()
            val discardsHistory = previous.isFile
            if (!current.renameTo(previous)) throw IOException("Cannot rotate debug log")
            if (discardsHistory && !truncated.isFile) truncated.writeText("1\n")
            open()
        }
        requireNotNull(output).write(bytes)
        size += bytes.size
        dirty = true
    }

    private fun open() {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create debug log directory")
        size = current.length()
        output = BufferedOutputStream(FileOutputStream(current, true), bufferBytes)
    }

    /** Returns whether there were records since the previous explicit flush. */
    fun flush(): Boolean {
        if (!dirty) return false
        output?.flush()
        dirty = false
        return true
    }

    fun close() {
        val stream = output
        output = null
        size = 0
        dirty = false
        stream?.close()
    }

    fun snapshot(): List<ByteArray> {
        flush()
        return listOf(previous, current).filter { it.exists() }.map { it.readBytes() }
    }

    fun clear() {
        // Closing before deletion prevents a later write from following a deleted inode.
        close()
        for (file in listOf(previous, current, truncated)) {
            if (file.exists() && !file.delete()) throw IOException("Cannot erase debug log")
        }
    }
}
