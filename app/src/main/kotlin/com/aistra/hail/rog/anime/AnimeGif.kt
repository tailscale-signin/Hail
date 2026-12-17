package com.aistra.hail.rog.anime

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/** GIF89a, 266:247 import canvas, 16 grayscale levels, infinite loop.
 * Uses a bounded fixed-width LZW literal stream: reset before the code size could grow.
 * No native library, external encoder, file permissions, or physical LED protocol assumed.
 */
internal object AnimeGif {
    const val WIDTH = 266
    const val HEIGHT = 247
    const val MAX_BYTES = 10_000_000
    private const val CLEAR = 16
    private const val END = 17
    private const val CODE_BITS = 5
    private const val LITERALS_PER_CLEAR = 12

    fun encode(config: AnimeConfig, checkActive: () -> Unit = {}, progress: (Int) -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream(64 * 1024)
        fun word(value: Int) { out.write(value and 255); out.write((value ushr 8) and 255) }
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        word(WIDTH); word(HEIGHT)
        out.write(0xF3); out.write(0); out.write(0) // global palette, 16 colors
        repeat(16) { level -> repeat(3) { out.write(level * 17) } }
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(3, 1, 0, 0, 0))
        val pixels = ByteArray(AnimeRenderer.COLS * AnimeRenderer.ROWS)
        val xMap = IntArray(WIDTH) { it * AnimeRenderer.COLS / WIDTH }
        val yMap = IntArray(HEIGHT) { it * AnimeRenderer.ROWS / HEIGHT * AnimeRenderer.COLS }
        for (index in 0 until config.frames) {
            checkActive()
            AnimeRenderer.frame(config, index, pixels)
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 4))
            word(config.delayCs)
            out.write(0); out.write(0)
            out.write(0x2C); word(0); word(0); word(WIDTH); word(HEIGHT); out.write(0)
            out.write(4) // LZW minimum code size
            val writer = SubBlocks(out)
            var count = 0
            writer.code(CLEAR)
            for (y in 0 until HEIGHT) {
                if (y % 32 == 0) checkActive()
                val row = yMap[y]
                for (x in 0 until WIDTH) {
                    if (count == LITERALS_PER_CLEAR) {
                        writer.code(CLEAR)
                        count = 0
                    }
                    writer.code(pixels[row + xMap[x]].toInt())
                    count++
                }
            }
            writer.code(END); writer.finish()
            check(out.size() < MAX_BYTES) { "GIF exceeds conservative 10 MB export budget" }
            progress((index + 1) * 100 / config.frames)
        }
        out.write(0x3B)
        return out.toByteArray()
    }

    private class SubBlocks(private val out: OutputStream) {
        private val block = ByteArray(255)
        private var used = 0
        private var bits = 0
        private var bitCount = 0
        fun code(value: Int) {
            bits = bits or (value shl bitCount)
            bitCount += CODE_BITS
            while (bitCount >= 8) {
                byte(bits and 255)
                bits = bits ushr 8
                bitCount -= 8
            }
        }
        private fun byte(value: Int) {
            block[used++] = value.toByte()
            if (used == block.size) flush()
        }
        private fun flush() {
            if (used == 0) return
            out.write(used); out.write(block, 0, used); used = 0
        }
        fun finish() {
            if (bitCount > 0) byte(bits and 255)
            flush(); out.write(0)
        }
    }
}
