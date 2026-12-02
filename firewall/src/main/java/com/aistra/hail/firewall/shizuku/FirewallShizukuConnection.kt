package com.aistra.hail.firewall.shizuku

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * The embedded firewall shares Hail's process-wide Shizuku connection and
 * permission coordinator. The privileged firewall helper retains its own
 * ownership/lease protocol; sharing authorization does not replace it.
 */
object FirewallShizukuConnection {
    enum class Status { STOPPED, UNSUPPORTED, PERMISSION_REQUIRED, DENIED, READY }

    data class State(val status: Status = Status.STOPPED, val generation: Long = 0) {
        val ready: Boolean get() = status == Status.READY
    }

    interface Host {
        val states: Flow<State>
        fun refresh(): State
        suspend fun requestPermission(): Boolean
    }

    @Volatile private var host: Host? = null

    fun install(connection: Host) {
        host = connection
    }

    fun states(): Flow<State> = host?.states ?: flowOf(State())

    // Fresh checks are required at operation boundaries; a cached READY state
    // is never sufficient to authorize firewall mutation.
    fun refresh(): State = host?.refresh() ?: State()

    // Only an explicit UI action calls this. No independent permission dialog
    // or second privileged server is created by the firewall.
    suspend fun requestPermission(): Boolean = host?.requestPermission() ?: false
}
