package com.aistra.hail.firewall.services

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.profiles.ProfileActivator
import com.aistra.hail.firewall.profiles.ProfileIcons
import com.aistra.hail.firewall.profiles.ProfileTileSlots
import com.aistra.hail.firewall.ui.MainActivity

abstract class ProfileTileService : TileService() {

    protected abstract val slot: Int

    private lateinit var prefs: SharedPreferences

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == MainActivity.KEY_PROFILES) refreshTile()
    }

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
    }

    override fun onStartListening() {
        super.onStartListening()
        runCatching { prefs.registerOnSharedPreferenceChangeListener(prefsListener) }.onFailure {
            android.util.Log.w("HailFirewall", "Could not observe tile preferences")
        }
        refreshTile()
    }

    override fun onStopListening() {
        super.onStopListening()
        stopObservingPreferences()
    }

    override fun onDestroy() {
        stopObservingPreferences()
        super.onDestroy()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    private fun stopObservingPreferences() {
        runCatching { prefs.unregisterOnSharedPreferenceChangeListener(prefsListener) }.onFailure {
            android.util.Log.w("HailFirewall", "Could not stop observing tile preferences")
        }
    }

    override fun onClick() {
        super.onClick()
        val profile = ProfileTileSlots.profileForSlot(this, slot)
        if (profile == null) {
            refreshTile()
            return
        }

        ProfileActivator.activateFromTile(applicationContext, profile)
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val profile = ProfileTileSlots.profileForSlot(this, slot)
        if (profile == null) {
            tile.label = getString(R.string.hail_fw_profile_tile_unassigned)
            tile.subtitle = null
            tile.icon = Icon.createWithResource(this, R.drawable.hail_fw_ic_profiles_24px)
            tile.state = Tile.STATE_UNAVAILABLE
        } else {
            tile.label = profile.name
            tile.subtitle = null
            tile.icon = Icon.createWithResource(this, ProfileIcons.resFor(profile.icon))
            tile.state = Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}

class ProfileTileService1 : ProfileTileService() {
    override val slot = 0
}

class ProfileTileService2 : ProfileTileService() {
    override val slot = 1
}

class ProfileTileService3 : ProfileTileService() {
    override val slot = 2
}

class ProfileTileService4 : ProfileTileService() {
    override val slot = 3
}

class ProfileTileService5 : ProfileTileService() {
    override val slot = 4
}
