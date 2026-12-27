package com.aistra.hail.privacy

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.aistra.hail.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@RequiresApi(24)
class PrivacyLockdownTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listener: Job? = null
    override fun onStartListening() {
        super.onStartListening()
        PrivacyRuntime.initialize(applicationContext)
        PrivacyRuntime.refreshState(applicationContext)
        listener?.cancel()
        listener = scope.launch { PrivacyRuntime.state.collect { render(it) } }
    }
    override fun onStopListening() { listener?.cancel(); listener = null; super.onStopListening() }
    override fun onClick() {
        super.onClick()
        val snapshot = PrivacyRuntime.state.value
        if (snapshot.busy || !PrivacyAutomationPolicy.mayToggleLockdown(Build.VERSION.SDK_INT, snapshot.lockdownRequested)) return
        val action = Intent(this, PrivacyLockdownActionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, action,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(action)
        }
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    private fun render(snapshot: PrivacyAutomationSnapshot) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.privacy_lockdown_surface_title)
        tile.state = when {
            !PrivacyAutomationPolicy.mayToggleLockdown(Build.VERSION.SDK_INT, snapshot.lockdownRequested) ||
                snapshot.busy -> Tile.STATE_UNAVAILABLE
            snapshot.lockdownRequested && snapshot.pending == 0 && snapshot.lockdownApplied > 0 -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = getString(PrivacyLockdownWidget.status(snapshot))
        tile.contentDescription = getString(PrivacyLockdownWidget.status(snapshot))
        tile.updateTile()
    }
}
