package com.aistra.hail.rog

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.aistra.hail.BuildConfig
import com.aistra.hail.charging.ChargingTileService

/** Manufacturer admission is separate from the model-specific hardware-write qualification. */
internal object RogDevice {
    fun isAsusManufacturer(manufacturer: String): Boolean =
        manufacturer.trim().equals("asus", ignoreCase = true)

    /** Lets the emulator test exercise real app detection and settings. Release builds ignore it. */
    @Volatile var posedFingerprint: String? = null
        get() = field.takeIf { BuildConfig.DEBUG }
    val fingerprint: String get() = posedFingerprint ?: Build.FINGERPRINT
    val isAsus: Boolean get() = isAsusManufacturer(Build.MANUFACTURER) || posedFingerprint != null

    fun configureChargingTile(context: Context) {
        val component = ComponentName(context, ChargingTileService::class.java)
        val manager = context.packageManager
        val state = if (isAsus) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        runCatching {
            if (manager.getComponentEnabledSetting(component) != state)
                manager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
        }
    }
}
