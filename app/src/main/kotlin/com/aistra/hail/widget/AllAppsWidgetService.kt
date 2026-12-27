package com.aistra.hail.widget

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.aistra.hail.R
import com.aistra.hail.app.HailData
import com.aistra.hail.utils.HLog
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.IconPack
import me.zhanghai.android.appiconloader.AppIconLoader
import java.text.Collator

/** Queries only the calling Android profile, including disabled launcher activities. */
internal object AllAppsWidgetCatalog {
    data class Entry(val packageName: String, val label: String, val info: ApplicationInfo)

    @Suppress("DEPRECATION")
    fun load(context: Context): List<Entry> {
        val manager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val flags = PackageManager.GET_DISABLED_COMPONENTS or PackageManager.GET_DISABLED_UNTIL_USED_COMPONENTS
        val candidates = manager.queryIntentActivities(intent, flags).toMutableList()
        // Include a hidden app only when Android identifies it as hidden and Hail manages it.
        // Retained metadata for uninstalled apps is never treated as an installed launcher target.
        val managed = HailData.selection.packages
        candidates += manager.queryIntentActivities(intent, flags or PackageManager.GET_UNINSTALLED_PACKAGES)
            .filter { result -> result.activityInfo?.applicationInfo?.let {
                it.packageName in managed && HPackages.isHidden(it)
            } == true }
        val collator = Collator.getInstance()
        return candidates.mapNotNull { result ->
            val activity = result.activityInfo ?: return@mapNotNull null
            val info = activity.applicationInfo ?: return@mapNotNull null
            if (!activity.exported || (!activity.enabled && info.enabled)) return@mapNotNull null
            val label = runCatching { info.loadLabel(manager).toString() }.getOrDefault(info.packageName)
            Entry(info.packageName, label.ifBlank { info.packageName }, info)
        }.distinctBy { it.packageName }.sortedWith { first, second ->
            collator.compare(first.label, second.label).takeIf { it != 0 }
                ?: first.packageName.compareTo(second.packageName)
        }
    }
}

class AllAppsWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = AllAppsWidgetFactory(applicationContext)
}

internal class AllAppsWidgetFactory(private val context: Context) : RemoteViewsService.RemoteViewsFactory {
    @Volatile private var entries = emptyList<AllAppsWidgetCatalog.Entry>()
    private data class Loader(val edge: Int, val adaptive: Boolean, val value: AppIconLoader)
    private var loader: Loader? = null

    @Synchronized private fun iconLoader(edge: Int): AppIconLoader {
        val adaptive = HailData.synthesizeAdaptiveIcons
        return loader?.takeIf { it.edge == edge && it.adaptive == adaptive }?.value
            ?: AppIconLoader(edge, adaptive, context).also { loader = Loader(edge, adaptive, it) }
    }

    override fun onCreate() = Unit
    override fun onDataSetChanged() {
        try {
            entries = AllAppsWidgetCatalog.load(context)
        } catch (e: RuntimeException) {
            // A transient package-manager or launcher restart must not erase the last usable grid.
            HLog.e(e)
        }
    }
    override fun onDestroy() {
        entries = emptyList()
        synchronized(this) { loader = null }
    }
    override fun getCount() = entries.size
    override fun getViewTypeCount() = 1
    override fun getLoadingView(): RemoteViews = RemoteViews(context.packageName, R.layout.widget_all_apps_item)
    override fun hasStableIds() = true
    override fun getItemId(position: Int) = entries.getOrNull(position)?.let { WidgetIdentity.itemId(it.packageName) } ?: 0L

    override fun getViewAt(position: Int): RemoteViews? {
        val entry = entries.getOrNull(position) ?: return null
        return RemoteViews(context.packageName, R.layout.widget_all_apps_item).apply {
            setTextViewText(R.id.widget_app_label, entry.label)
            setContentDescription(R.id.widget_app_item, context.getString(R.string.all_apps_widget_launch, entry.label))
            val edge = WidgetIconBudget.edge(context.resources.getDimensionPixelSize(R.dimen.app_icon_size))
            val icon = runCatching {
                val source = IconPack.loadIcon(entry.packageName, targetSize = edge)
                    ?: iconLoader(edge).loadIcon(entry.info)
                boundedIcon(source, edge)
            }.getOrNull()
            if (icon != null) setImageViewBitmap(R.id.widget_app_icon, icon)
            else setImageViewResource(R.id.widget_app_icon, R.drawable.ic_baseline_android)
            setOnClickFillInIntent(R.id.widget_app_item, Intent().putExtra(HailData.KEY_PACKAGE, entry.packageName))
        }
    }

    /** Copy into a bounded allocation; a reused loader bitmap may own a larger buffer. */
    private fun boundedIcon(source: Bitmap?, edge: Int): Bitmap? {
        if (source == null || source.isRecycled) return null
        val size = WidgetIconBudget.fit(source.width, source.height, edge) ?: return null
        val bounded = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bounded).drawBitmap(source, null, Rect(0, 0, size.width, size.height),
                Paint(Paint.FILTER_BITMAP_FLAG))
            check(bounded.allocationByteCount <= WidgetIconBudget.MAX_BYTES)
            return bounded
        } catch (failure: RuntimeException) {
            bounded.recycle()
            throw failure
        }
    }
}
