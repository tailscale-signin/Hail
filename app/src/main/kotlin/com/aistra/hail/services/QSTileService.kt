package com.aistra.hail.services

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.preference.PreferenceManager
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.utils.HLog
import com.aistra.hail.utils.HSystem
import com.aistra.hail.utils.HTarget

@RequiresApi(Build.VERSION_CODES.N)
class QSTileService : TileService() {
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == HailData.TILE_ACTION || key == HailData.AUTO_FREEZE_AFTER_LOCK) updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        PreferenceManager.getDefaultSharedPreferences(this).registerOnSharedPreferenceChangeListener(changes)
        updateTile()
    }

    override fun onStopListening() {
        PreferenceManager.getDefaultSharedPreferences(this).unregisterOnSharedPreferenceChangeListener(changes)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val action = HailData.tileAction
        if (action == HailData.AUTO_FREEZE_AFTER_LOCK) {
            val enable = !HailData.autoFreezeAfterLock
            if (isLocked) unlockAndRun { setAutoFreeze(enable) } else setAutoFreeze(enable)
            return
        }
        val intent = Intent(HailApi.quickAction(action) ?: return)
            .setClass(this, InternalActionActivity::class.java)
            .putExtra(HailApi.EXTRA_ORIGIN, HailApi.TILE)
        launch(intent)
    }

    private fun setAutoFreeze(enable: Boolean) {
        // Unlock may complete after the user changed the tile or the preference elsewhere.
        if (HailData.tileAction != HailData.AUTO_FREEZE_AFTER_LOCK || HailData.autoFreezeAfterLock == enable) return
        if (enable && !HSystem.checkOpUsageStats(this)) {
            launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        HailData.autoFreezeAfterLock = enable
        app.setAutoFreezeService(context = this)
        updateTile()
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (HTarget.U) startActivityAndCollapse(PendingIntent.getActivity(
                this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )) else startActivityAndCollapse(intent)
        } catch (error: RuntimeException) {
            HLog.e(error)
        }
    }

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val action = HailData.tileAction
        val id = HailApi.quickAction(action)
        tile.icon = Icon.createWithResource(this, when (id) {
            HailApi.ACTION_UNFREEZE_ALL -> R.drawable.ic_round_unfrozen
            HailApi.ACTION_LOCK, HailApi.ACTION_LOCK_FREEZE -> R.drawable.ic_outline_lock
            else -> R.drawable.ic_round_frozen
        })
        tile.label = resources.getStringArray(R.array.tile_action_entries)
            .getOrNull(HailData.TILE_ACTION_VALUES.indexOf(action)) ?: getString(R.string.tile_action)
        tile.state = when {
            action == HailData.AUTO_FREEZE_AFTER_LOCK -> if (HailData.autoFreezeAfterLock) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            id != null -> Tile.STATE_ACTIVE
            else -> Tile.STATE_UNAVAILABLE
        }
        tile.updateTile()
    }
}
