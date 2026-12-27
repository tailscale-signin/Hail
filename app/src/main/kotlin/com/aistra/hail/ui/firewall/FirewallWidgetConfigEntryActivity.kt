package com.aistra.hail.ui.firewall

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.ui.FirewallWidgetConfigActivity
import com.aistra.hail.firewall.ui.ProfileWidgetConfigActivity
import com.aistra.hail.firewall.widgets.FirewallWidgetProvider
import com.aistra.hail.firewall.widgets.ProfileWidgetProvider
import com.aistra.hail.ui.DeviceUnlock
import com.aistra.hail.ui.protectContent

/** Launchers enter through Hail's authentication before any Firewall configuration is shown. */
class FirewallWidgetConfigEntryActivity : FragmentActivity() {
    private val unlock = DeviceUnlock(this)
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var destination: Class<out Activity>? = null
    private var authenticating = false
    private var forwarded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        window.protectContent()
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        // This entry must remain blank while device authentication is pending.
        setContentView(FrameLayout(this))
        widgetId = runCatching {
            intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
        destination = configurationForWidget()
        if (destination == null) finish()
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing || forwarded || destination == null || authenticating) return
        if (!HailData.biometricLogin) {
            forwardConfiguration()
        } else {
            authenticating = true
            unlock.request { allowed ->
                authenticating = false
                if (!isFinishing && !isDestroyed) {
                    if (allowed) forwardConfiguration() else finish()
                }
            }
        }
    }

    private fun configurationForWidget(): Class<out Activity>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || widgetId <= AppWidgetManager.INVALID_APPWIDGET_ID) return null
        val provider = runCatching {
            AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider
        }.getOrNull() ?: return null
        return when (provider) {
            ComponentName(this, FirewallWidgetProvider::class.java) -> FirewallWidgetConfigActivity::class.java
            ComponentName(this, ProfileWidgetProvider::class.java) -> ProfileWidgetConfigActivity::class.java
            else -> null
        }
    }

    private fun forwardConfiguration() {
        val target = destination
        // A widget may be deleted while the unlock prompt is open. Validate again,
        // and derive the destination from Android's provider record, never caller extras.
        if (forwarded || target == null || configurationForWidget() != target) {
            finish()
            return
        }
        forwarded = true
        val next = Intent(this, target)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            .addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
        // The internal screen retains Firewall's optional AppLock and returns the
        // launcher's widget result directly. Caller flags, URIs and extras are discarded.
        try {
            startActivity(next)
        } catch (failure: RuntimeException) {
            forwarded = false
            setResult(Activity.RESULT_CANCELED)
            com.aistra.hail.utils.HLog.e(failure)
        }
        finish()
    }
}
