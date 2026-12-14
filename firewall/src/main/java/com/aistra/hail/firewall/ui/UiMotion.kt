package com.aistra.hail.firewall.ui

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.provider.Settings

/** Decorative motion follows the system setting, including Hail's supported API 23 floor. */
object UiMotion {
    fun enabled(context: Context): Boolean = if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
    else Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}
