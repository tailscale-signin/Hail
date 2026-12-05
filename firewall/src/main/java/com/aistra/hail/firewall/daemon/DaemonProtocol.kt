package com.aistra.hail.firewall.daemon

/** Bounded, typed daemon transport; unknown shell operations are potentially mutating. */
internal object DaemonProtocol {
    const val INFO_COMMAND = "fw-daemon-info"
    const val STOP_COMMAND = "fw-stop-idle"
    const val INFO_REPLY = "OK HAIL-FIREWALL 4"
    const val STOP_REPLY = "OK STOPPING"
    const val UNCERTAIN = "[LADB_REPLY_UNCERTAIN]"
    const val MAX_TYPED_REPLY = 2 * 1024 * 1024

    fun isReadOnly(command: String): Boolean = command in setOf(
        "ping", "status", "fw-snapshot", "fw-chain-get", "fg-task", INFO_COMMAND,
        "fw-capabilities", "fw-verification-metrics"
    ) || command.matches(Regex("fw-uid-get [0-9]+:[0-9]+")) ||
        command.matches(Regex("fw-package-uid [0-9]+:[A-Za-z0-9_.]+")) ||
        command.matches(Regex("fw-uid-get-batch [0-9]+:[0-9]+(,[0-9]+:[0-9]+){0,127}"))

    fun timeoutMs(command: String): Int = when {
        command == "fw-snapshot" || command.startsWith("fw-uid-get-batch ") -> 10_000
        !isReadOnly(command) -> 35_000
        else -> 5_000
    }

    // Older generations remain usable for owned recovery; never replace an active helper.
    fun isCurrent(reply: String): Boolean = reply.trim() in setOf("OK HAIL-FIREWALL 2", "OK HAIL-FIREWALL 3", INFO_REPLY)
    fun supportsUidBatches(reply: String): Boolean = reply.trim() in setOf("OK HAIL-FIREWALL 3", INFO_REPLY)
    fun supportsDiagnostics(reply: String): Boolean = reply.trim() == INFO_REPLY
    fun stopAccepted(reply: String): Boolean = reply.trim() == STOP_REPLY
    fun isUncertain(reply: String?): Boolean = reply?.contains(UNCERTAIN) == true
}
