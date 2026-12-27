package com.aistra.hail.privacy

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import android.widget.Toast
import com.aistra.hail.R

class PrivacyLockdownWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        PrivacyRuntime.initialize(context.applicationContext)
        PrivacyRuntime.refreshState(context.applicationContext)
        ids.forEach { manager.updateAppWidget(it, views(context, it)) }
    }
    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        onUpdate(context, AppWidgetManager.getInstance(context), newWidgetIds)
    }
    companion object {
        fun requestPin(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            if (Build.VERSION.SDK_INT >= 26 && manager.isRequestPinAppWidgetSupported) {
                runCatching { manager.requestPinAppWidget(ComponentName(context, PrivacyLockdownWidget::class.java), null, null) }
                    .onFailure { Toast.makeText(context, R.string.privacy_lockdown_widget_manual, Toast.LENGTH_SHORT).show() }
            } else Toast.makeText(context, R.string.privacy_lockdown_widget_manual, Toast.LENGTH_SHORT).show()
        }
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            manager.getAppWidgetIds(ComponentName(context, PrivacyLockdownWidget::class.java))
                .forEach { manager.updateAppWidget(it, views(context, it)) }
        }
        internal fun status(value: PrivacyAutomationSnapshot): Int = when {
            !PrivacyAutomationPolicy.mayToggleLockdown(Build.VERSION.SDK_INT, value.lockdownRequested) ->
                R.string.privacy_firewall_requirement
            value.busy -> R.string.privacy_lockdown_surface_busy
            value.pending > 0 -> R.string.privacy_lockdown_surface_partial
            value.lockdownRequested && value.lockdownApplied > 0 -> R.string.privacy_lockdown_surface_active
            value.lockdownRequested -> R.string.privacy_lockdown_surface_requested
            else -> R.string.privacy_lockdown_surface_ready
        }
        private fun views(context: Context, id: Int) = RemoteViews(context.packageName, R.layout.widget_privacy_lockdown).apply {
            val value = PrivacyRuntime.state.value
            setTextViewText(R.id.privacy_lockdown_widget_status, context.getString(status(value)))
            if (value.busy || !PrivacyAutomationPolicy.mayToggleLockdown(Build.VERSION.SDK_INT, value.lockdownRequested)) {
                setOnClickPendingIntent(R.id.privacy_lockdown_widget, null)
                return@apply
            }
            setOnClickPendingIntent(R.id.privacy_lockdown_widget, PendingIntent.getActivity(context, id,
                Intent(context, PrivacyLockdownActionActivity::class.java).setData(Uri.parse("hail-widget://privacy-lockdown/$id"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
    }
}
