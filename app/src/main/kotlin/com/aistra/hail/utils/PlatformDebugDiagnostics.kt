package com.aistra.hail.utils

import android.os.Build
import android.os.StrictMode
import com.aistra.hail.BuildConfig

/** Local debug diagnostics only. This does not opt into broader launch privileges. */
internal object PlatformDebugDiagnostics {
    fun enableBlockedLaunchDetection() {
        if (BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 36) {
            StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder(StrictMode.getVmPolicy())
                .detectBlockedBackgroundActivityLaunch()
                .penaltyLog()
                .build())
        }
    }
}
