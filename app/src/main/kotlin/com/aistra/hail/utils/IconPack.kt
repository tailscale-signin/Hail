package com.aistra.hail.utils

import android.annotation.SuppressLint
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.HailData

object IconPack {
    private data class Index(val pack: String, val resources: Resources, val icons: Map<String, String>)
    private var loaded: Index? = null

    @Synchronized fun clear() { loaded = null }

    @SuppressLint("DiscouragedApi")
    fun loadIcon(packageName: String, pack: String = HailData.iconPack,
                 targetSize: Int = app.resources.getDimensionPixelSize(com.aistra.hail.R.dimen.app_icon_size)): Bitmap? {
        if (pack == HailData.ACTION_NONE) return null
        return runCatching {
            val index = index(pack)
            val name = index.icons[packageName] ?: return null
            val id = index.resources.getIdentifier(name, "drawable", pack)
            if (id != 0) decodeIcon(index.resources, id, targetSize.coerceIn(1, 512)) else null
        }.getOrNull()
    }

    /** Decode only the pixels needed by this surface, including vector/adaptive pack drawables. */
    internal fun decodeIcon(resources: Resources, id: Int, size: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
        BitmapFactory.decodeResource(resources, id, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > size * 2) sample *= 2
            val decoded = BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply {
                inSampleSize = sample
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: return null
            val scale = minOf(1f, size.toFloat() / maxOf(decoded.width, decoded.height))
            if (scale == 1f) return decoded
            val resized = Bitmap.createScaledBitmap(decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true)
            if (resized !== decoded) decoded.recycle()
            return resized
        }
        @Suppress("DEPRECATION")
        val drawable = resources.getDrawable(id, null).mutate()
        val result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(result))
        return result
    }

    @SuppressLint("DiscouragedApi")
    @Synchronized private fun index(pack: String): Index {
        loaded?.takeIf { it.pack == pack }?.let { return it }
        val resources = app.packageManager.getResourcesForApplication(pack)
        val id = resources.getIdentifier("appfilter", "xml", pack)
        val icons = mutableMapOf<String, String>()
        if (id != 0) resources.getXml(id).use { parser ->
            while (parser.eventType != XmlResourceParser.END_DOCUMENT) {
                if (parser.eventType == XmlResourceParser.START_TAG) {
                    val pkg = parser.getAttributeValue(null, "component")?.substringAfter('{')?.substringBefore('/')?.removeSuffix("}")
                    val drawable = parser.getAttributeValue(null, "drawable")
                    if (pkg != null && drawable != null && pkg !in icons) icons[pkg] = drawable
                }
                parser.next()
            }
        }
        return Index(pack, resources, icons).also { loaded = it }
    }
}
