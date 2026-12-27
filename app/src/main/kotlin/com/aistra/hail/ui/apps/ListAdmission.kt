package com.aistra.hail.ui.apps

/** A query can be debouncing, a snapshot loading or a DiffUtil commit still in flight. */
internal object ListAdmission {
    fun <T> visible(requested: String, applied: String, busy: Boolean, result: List<T>?, shown: List<T>): List<T>? =
        if (busy || requested != applied || result == null || shown != result) null else shown.toList()

    fun stateAllowed(changingFrozen: Boolean, enabled: Boolean, frozen: Boolean, unfrozen: Boolean) =
        enabled || if (changingFrozen) unfrozen else frozen
}
