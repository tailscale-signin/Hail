package com.aistra.hail.firewall.services

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.utils.FirewallControlPresentation
import com.aistra.hail.firewall.utils.FirewallControlTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

class FirewallTileService : TileService() {

    private lateinit var sharedPreferences: SharedPreferences
    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private var updates: Job? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (FirewallControlPresentation.changed(key)) updateTile()
    }

    override fun onCreate() {
        super.onCreate()
        sharedPreferences = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
        runCatching { sharedPreferences.registerOnSharedPreferenceChangeListener(prefsListener) }
        updates?.cancel()
        updates = scope.launch { FirewallOperations.state.collect { updateTile() } }
    }

    override fun onStopListening() {
        super.onStopListening()
        updates?.cancel()
        updates = null
        runCatching { sharedPreferences.unregisterOnSharedPreferenceChangeListener(prefsListener) }
    }

    override fun onClick() {
        super.onClick()
        // The application queue owns the work. Hiding Quick Settings may destroy this service.
        FirewallOperations.control(applicationContext, FirewallControlTrace.Source.QUICK_SETTINGS)
        updateTile()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { sharedPreferences.unregisterOnSharedPreferenceChangeListener(prefsListener) }
        job.cancel()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val state = FirewallControlPresentation.state(this, sharedPreferences)
        tile.state = if (state.manualIntent) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.hail_fw_manual_firewall)
        val title = FirewallControlPresentation.title(this, state)
        val detail = FirewallControlPresentation.detail(this, state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = title
        tile.contentDescription = listOf(title, detail).filter(String::isNotBlank).joinToString(". ")
        tile.icon = Icon.createWithResource(this, R.drawable.hail_fw_ic_quick_tile)
        tile.updateTile()
    }
}
