package com.aistra.hail.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aistra.hail.app.HailData
import com.aistra.hail.work.HWork

class ScreenOffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_SCREEN_OFF -> {
                if (HailData.autoFreezeAfterLock) HWork.setAutoFreeze(true)
                com.aistra.hail.privacy.PrivacyRuntime.onScreenChanged(context, true)
            }
            Intent.ACTION_SCREEN_ON -> {
                HWork.cancelScreenOffAutoFreeze()
                com.aistra.hail.privacy.PrivacyRuntime.onScreenChanged(context, false)
            }
        }
    }
}
