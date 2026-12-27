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
import com.aistra.hail.firewall.ui.ProtectionPresentation
import com.aistra.hail.firewall.utils.FirewallControlPresentation
import com.aistra.hail.firewall.utils.FirewallControlTrace
import com.aistra.hail.firewall.utils.ProtectionSnapshots
import com.aistra.hail.firewall.utils.ProtectionOwner
import com.aistra.hail.firewall.utils.FirewallProtectionState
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
    private var rendering: Job? = null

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
        runCatching { sharedPreferences.registerOnSharedPreferenceChangeListener(prefsListener) }.onFailure {
            android.util.Log.w("HailFirewall", "Could not observe tile preferences")
        }
        updates?.cancel()
        updates = scope.launch { FirewallOperations.state.collect { updateTile() } }
    }

    override fun onStopListening() {
        super.onStopListening()
        updates?.cancel()
        updates = null
        rendering?.cancel()
        rendering = null
        stopObservingPreferences()
    }

    private fun stopObservingPreferences() {
        runCatching { sharedPreferences.unregisterOnSharedPreferenceChangeListener(prefsListener) }.onFailure {
            android.util.Log.w("HailFirewall", "Could not stop observing tile preferences")
        }
    }

    override fun onClick() {
        super.onClick()
        // The application queue owns the work. Hiding Quick Settings may destroy this service.
        FirewallOperations.control(applicationContext, FirewallControlTrace.Source.QUICK_SETTINGS)
        updateTile()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopObservingPreferences()
        job.cancel()
    }

    private fun updateTile() {
        rendering?.cancel()
        rendering = scope.launch {
            // Busy rendering must not wait behind the same mutation lock held by
            // the operation. No protection claim is made while work is pending.
            val initialState = FirewallControlPresentation.state(this@FirewallTileService, sharedPreferences)
            if (initialState.busy) {
                qsTile?.apply {
                    state = Tile.STATE_INACTIVE
                    label = getString(R.string.hail_fw_manual_firewall)
                    val updating = getString(R.string.hail_fw_control_updating)
                    contentDescription = updating
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) subtitle = updating
                    icon = Icon.createWithResource(this@FirewallTileService, R.drawable.hail_fw_ic_quick_tile)
                    updateTile()
                }
                return@launch
            }
            val snapshot = try { ProtectionSnapshots.capture(applicationContext) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                qsTile?.apply {
                    state = Tile.STATE_UNAVAILABLE
                    label = getString(R.string.hail_fw_manual_firewall)
                    contentDescription = getString(R.string.hail_fw_control_recovering)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) subtitle = contentDescription
                    updateTile()
                }
                return@launch
            }
            val tile = qsTile ?: return@launch
            val state = FirewallControlPresentation.state(this@FirewallTileService, sharedPreferences)
            val verifiedManual = snapshot.manualRequested && snapshot.manualState == FirewallProtectionState.PROTECTED &&
                !snapshot.manualPendingChain && snapshot.targets.values.any {
                    it.verified && !it.pendingRelease && ProtectionOwner.MANUAL in it.owners
                }
            tile.state = if (verifiedManual && !state.busy) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = getString(R.string.hail_fw_manual_firewall)
            val title = FirewallControlPresentation.title(this@FirewallTileService, state)
            val summary = ProtectionPresentation.summary(this@FirewallTileService, snapshot)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = if (state.busy) title else summary
            tile.contentDescription = listOf(title, summary, FirewallControlPresentation.detail(this@FirewallTileService, state))
                .filter(String::isNotBlank).distinct().joinToString(". ")
            tile.icon = Icon.createWithResource(this@FirewallTileService, R.drawable.hail_fw_ic_quick_tile)
            tile.updateTile()
        }
    }
}
