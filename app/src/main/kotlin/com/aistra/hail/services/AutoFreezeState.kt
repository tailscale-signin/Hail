package com.aistra.hail.services

/** The same component can be an Android-bound listener without being a started service. */
internal data class AutoFreezeState(
    val foreground: Boolean,
    val notificationAction: Boolean,
    val componentEnabled: Boolean
) {
    companion object {
        fun resolve(screenObserver: Boolean, hasWhitelist: Boolean, skipNotifying: Boolean) =
            AutoFreezeState(screenObserver, screenObserver && hasWhitelist, screenObserver || skipNotifying)
    }
}
