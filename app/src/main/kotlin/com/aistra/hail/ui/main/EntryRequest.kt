package com.aistra.hail.ui.main

/** An intent can arrive before the host resumes, during unlock, or while already visible. */
internal enum class EntryRequest {
    FIREWALL, BATTERY;

    fun ready(resumed: Boolean, stateSaved: Boolean, locked: Boolean) = resumed && !stateSaved && !locked

    companion object {
        fun resolve(battery: Boolean, firewall: Boolean, asus: Boolean): EntryRequest? = when {
            battery && asus -> BATTERY
            firewall -> FIREWALL
            else -> null
        }
    }
}
