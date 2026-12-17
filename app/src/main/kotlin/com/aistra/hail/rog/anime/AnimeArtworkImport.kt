package com.aistra.hail.rog.anime

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** Bounded, local-only static artwork conversion; animated sources yield a single decoded frame. */
internal object AnimeArtworkImport {
    private const val MAX_INPUT = 8 * 1024 * 1024
    private const val MAX_DIMENSION = 16384

    fun read(resolver: ContentResolver, uri: Uri, checkActive: () -> Unit = {}): String {
        val data = requireNotNull(resolver.openInputStream(uri)) { "Cannot read selected image" }.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                check(out.size() + count <= MAX_INPUT) { "Image exceeds 8 MB import limit" }
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        require(bounds.outWidth in 1..MAX_DIMENSION && bounds.outHeight in 1..MAX_DIMENSION) {
            "Unsupported image or dimensions"
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        checkActive()
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, options)) { "Image decoding failed" }
        try {
            check(bitmap.width <= 1024 && bitmap.height <= 1024) { "Decoded image exceeds safe dimensions" }
            val scaled = Bitmap.createScaledBitmap(bitmap, AnimeRenderer.COLS, AnimeRenderer.ROWS, true)
            try {
                return AnimeArtwork.fromLevels { x, y ->
                    val argb = scaled.getPixel(x, y)
                    val alpha = (argb ushr 24) / 255.0
                    val luma = .2126 * ((argb ushr 16) and 255) +
                        .7152 * ((argb ushr 8) and 255) + .0722 * (argb and 255)
                    (alpha * luma * 15 / 255).roundToInt()
                }
            } finally { if (scaled !== bitmap) scaled.recycle() }
        } finally { bitmap.recycle() }
    }
}
