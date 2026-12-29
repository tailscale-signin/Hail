package com.aistra.hail.firewall.privacy

import android.content.Context
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.services.ForegroundDetectionService

/** In-process event delivery from the existing task observer; no launch history or second poller. */
object ForegroundPrivacyEvents {
    @Volatile private var consumer: ((String?) -> Unit)? = null
    @Volatile private var additional: ((String?) -> Unit)? = null
    @Volatile private var privacyRequested = false
    val requested: Boolean get() = privacyRequested || powerRequested
    val powerRequested: Boolean get() = additional != null
    val observerActive: Boolean get() = requested && ForegroundTaskWatcher.isActive
    fun setConsumer(context: Context, enabled: Boolean, onTask: (String?) -> Unit) {
        val previous = consumer
        consumer = if (enabled) onTask else null
        privacyRequested = enabled
        if (!enabled) previous?.invoke(null)
        ForegroundDetectionService.sync(context)
    }
    /** A second in-process consumer shares the same task subscription. */
    fun setPowerConsumer(context: Context, onTask: ((String?) -> Unit)?) {
        additional = onTask
        com.aistra.hail.firewall.services.ForegroundDetectionService.sync(context)
    }
    internal fun dispatch(key: String?) {
        consumer?.invoke(key)
        additional?.invoke(key)
    }
}
