package com.aistra.hail.firewall.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.FirewallControlPresentation
import com.aistra.hail.firewall.utils.FirewallControlTrace

class FirewallWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        WidgetTheme.clear(context, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_CLICK) {
            val app = context.applicationContext
            // The queued inverse uses durable intent, including an OFF request while cleanup is offline.
            FirewallOperations.control(app, FirewallControlTrace.Source.WIDGET).invokeOnCompletion {
                // Run after the shared queue settles, even when this receiver has already returned.
                app.sendBroadcast(Intent(app, FirewallWidgetProvider::class.java)
                    .setAction(MainActivity.ACTION_FIREWALL_STATE_CHANGED))
            }
            updateWidgets(app)
        } else if (intent.action == MainActivity.ACTION_FIREWALL_STATE_CHANGED) {
            updateWidgets(context)
        }
    }

    companion object {
        const val ACTION_WIDGET_CLICK = "com.aistra.hail.firewall.ACTION_WIDGET_CLICK"

        private fun updateWidgets(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            manager.getAppWidgetIds(ComponentName(context, FirewallWidgetProvider::class.java)).forEach {
                updateAppWidget(context, manager, it)
            }
        }

        fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val sharedPreferences = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val state = FirewallControlPresentation.state(context, sharedPreferences)
            val views = RemoteViews(context.packageName, R.layout.hail_fw_widget_firewall)
            val theme = WidgetTheme.of(context, appWidgetId)
            views.setInt(R.id.hail_fw_widget_layout, "setBackgroundResource", theme.backgroundRes)
            views.setImageViewResource(
                R.id.hail_fw_widget_icon,
                if (state.manualIntent) R.drawable.hail_fw_ic_widget_network_blocked else R.drawable.hail_fw_ic_widget_network_allowed
            )
            views.setContentDescription(R.id.hail_fw_widget_layout,
                listOf(FirewallControlPresentation.title(context, state),
                    FirewallControlPresentation.detail(context, state)).filter(String::isNotBlank).joinToString(". "))
            theme.applyContent(context, views, R.id.hail_fw_widget_icon)

            val intent = Intent(context, FirewallWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_CLICK
            }
            val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.hail_fw_widget_layout, pendingIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
