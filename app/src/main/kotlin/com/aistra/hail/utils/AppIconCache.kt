package com.aistra.hail.utils

import android.content.Context
import android.content.ComponentCallbacks2
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.widget.ImageView
import androidx.collection.LruCache
import com.aistra.hail.R
import com.aistra.hail.app.HailData
import kotlinx.coroutines.*
import me.zhanghai.android.appiconloader.AppIconLoader

object AppIconCache {
    private data class Key(val pkg: String, val user: Int, val size: Int, val pack: String, val adaptive: Boolean,
                           val version: Long, val packVersion: Long, val source: String?, val resource: Int)
    // Icons must not reserve a quarter of the app heap on high-memory devices.
    private val cache = object : LruCache<Key, Bitmap>(iconBudgetKiB(Runtime.getRuntime().maxMemory())) {
        override fun sizeOf(key: Key, value: Bitmap) = ((value.byteCount + 1023) / 1024).coerceAtLeast(1)
    }
    private val monitor = Any()
    private var nextVersion = 0L
    private var globalVersion = 0L
    private val versions = mutableMapOf<String, Long>()
    private val loaders = mutableMapOf<Pair<Int, Boolean>, AppIconLoader>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val dispatcher = Dispatchers.IO.limitedParallelism(4)
    private val loaderScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val shared = SharedLoad<Key, Bitmap?>(loaderScope, cancelWhenUnused = true)
    private val grayscaleFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    private val frozenFilter = ColorMatrixColorFilter(ColorMatrix().apply {
        setSaturation(0f)
        // Keep frozen icons in a readable dark-grey band: black becomes 13 and
        // white becomes 128, with a linear luminance ramp and unchanged alpha.
        // This is a view filter; the cached full-colour bitmap remains reusable.
        val range = (128f - 13f) / 255f
        postConcat(ColorMatrix(floatArrayOf(
            range, 0f, 0f, 0f, 13f,
            0f, range, 0f, 0f, 13f,
            0f, 0f, range, 0f, 13f,
            0f, 0f, 0f, 1f, 0f
        )))
    })

    fun applyFilter(view: ImageView, grayscale: Boolean, darken: Boolean = false) {
        view.colorFilter = when {
            darken -> frozenFilter
            grayscale -> grayscaleFilter
            else -> null
        }
    }

    fun clear() {
        synchronized(monitor) {
            globalVersion = ++nextVersion
            versions.clear()
            cache.evictAll()
            synchronized(this) { loaders.clear() }
        }
        IconPack.clear()
    }

    fun version(packageName: String): Long = synchronized(monitor) {
        maxOf(globalVersion, versions[packageName] ?: 0L)
    }

    fun displayVersion(packageName: String): Long = maxOf(version(packageName), version(HailData.iconPack))

    fun invalidatePackage(packageName: String) {
        synchronized(monitor) {
            versions[packageName] = ++nextVersion
            cache.snapshot().keys.filter { it.pkg == packageName || it.pack == packageName }.forEach(cache::remove)
        }
        if (packageName == HailData.iconPack) IconPack.clear()
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                cache.evictAll()
                synchronized(this) { loaders.clear() }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ->
                cache.trimToSize(cache.maxSize() / 2)
        }
    }

    internal fun iconBudgetKiB(maxHeapBytes: Long): Int =
        (maxHeapBytes / (16 * 1024)).coerceIn(1024L, 16L * 1024).toInt()

    @Synchronized private fun loader(context: Context, key: Key) = loaders.getOrPut(key.size to key.adaptive) {
        AppIconLoader(key.size, key.adaptive, context.applicationContext)
    }

    fun loadIconBitmapAsync(context: Context, info: ApplicationInfo, userId: Int, view: ImageView,
                            setColorFilter: Boolean = false, darken: Boolean = false): Job = scope.launch {
        val size = (view.measuredWidth.takeIf { it > 0 } ?: context.resources.getDimensionPixelSize(R.dimen.app_icon_size)).coerceIn(1, 512)
        val pack = HailData.iconPack
        val key = Key(info.packageName, userId, size, pack, HailData.synthesizeAdaptiveIcons,
            version(info.packageName), version(pack), info.sourceDir, info.icon)
        applyFilter(view, setColorFilter, darken)
        cache[key]?.let { view.setImageBitmap(it); return@launch }
        view.setImageDrawable(null)
        val bitmap = shared.await(key) {
            cache[key] ?: runCatching {
                IconPack.loadIcon(key.pkg, key.pack, key.size) ?: loader(context, key).loadIcon(info, false)
            }.getOrNull()?.also { bitmap ->
                currentCoroutineContext().ensureActive()
                synchronized(monitor) {
                    if (version(key.pkg) == key.version && version(key.pack) == key.packVersion) cache.put(key, bitmap)
                }
            }
        }
        // Cancelling a recycled row cancels only its await; another visible row shares this decode.
        if (version(key.pkg) != key.version || version(key.pack) != key.packVersion) return@launch
        if (bitmap != null) view.setImageBitmap(bitmap) else view.setImageDrawable(context.packageManager.defaultActivityIcon)
    }
}
