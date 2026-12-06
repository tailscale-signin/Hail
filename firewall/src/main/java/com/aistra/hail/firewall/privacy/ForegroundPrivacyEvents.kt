package com.aistra.hail.firewall.privacy

import android.content.Context
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.services.ForegroundDetectionService

/** In-process event delivery from the existing task observer; no launch history or second poller. */
object ForegroundPrivacyEvents {
    @Volatile private var consumer: ((String?) -> Unit)? = null
    @Volatile var requested: Boolean = false
        private set
    val observerActive: Boolean get() = requested && ForegroundTaskWatcher.isActive
    fun setConsumer(context: Context, enabled: Boolean, onTask: (String?) -> Unit) {
        val previous = consumer
        consumer = if (enabled) onTask else null
        requested = enabled
        if (!enabled) previous?.invoke(null)
        ForegroundDetectionService.sync(context)
    }
    internal fun dispatch(key: String?) { consumer?.invoke(key) }
}
