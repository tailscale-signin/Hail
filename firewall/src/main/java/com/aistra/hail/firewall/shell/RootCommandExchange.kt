package com.aistra.hail.firewall.shell

/** A helper request is never blindly resent when delivery or execution is uncertain. */
internal class RootCommandExchange(
    private val send: (String) -> Unit,
    private val receive: () -> String?
) {
    private var awaitingLateReply = false
    private var transportPoisoned = false

    fun execute(command: String): String {
        if (transportPoisoned) return "Error: root helper transport requires recovery [ROOT_WRITE_UNCERTAIN]"
        if (awaitingLateReply) {
            // Consume the old reply only to resynchronize. It is not proof of this request.
            if (receive() == null) return "Error: earlier root helper command is unresolved [ROOT_REPLY_PENDING]"
            awaitingLateReply = false
        }
        try {
            send(command)
        } catch (_: Exception) {
            // A partial write may have reached the helper. Do not send another line.
            transportPoisoned = true
            return "Error: root helper command delivery is uncertain [ROOT_WRITE_UNCERTAIN]"
        }
        // Set this before blocking: an interrupted/failed receive must leave the
        // request outstanding, just like a timeout.
        awaitingLateReply = true
        val response = receive()
        if (response != null) {
            awaitingLateReply = false
            return response
        }
        return "Error: root helper reply timed out; verify current state before retrying [ROOT_REPLY_PENDING]"
    }

    companion object {
        fun isUncertain(response: String?): Boolean = response != null &&
            (response.contains("[ROOT_REPLY_PENDING]") || response.contains("[ROOT_WRITE_UNCERTAIN]"))
    }
}
