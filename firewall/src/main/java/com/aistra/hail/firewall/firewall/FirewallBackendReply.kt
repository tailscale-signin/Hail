package com.aistra.hail.firewall.firewall

import java.util.concurrent.CancellationException

/** Strict, operation-local decoding; never infer success from a missing or malformed reply. */
internal object FirewallBackendReply {
    data class Snapshot(val enabled: Boolean, val targets: Set<Pair<Int, Int>>)

    inline fun <T> capture(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    fun detail(failure: Throwable): String =
        failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName

    fun requireText(value: String?, stage: String): String =
        value?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException("$stage: helper returned no result")

    private fun reject(stage: String, value: String): Nothing {
        // Do not include unrecognized snapshot contents (UIDs/owner-map data) in an error.
        val detail = if (value.startsWith("Error", ignoreCase = true)) value.take(512)
            else "unexpected or malformed helper reply"
        throw IllegalStateException("$stage: $detail")
    }

    fun snapshot(value: String): Snapshot {
        val fields = value.split(';')
        if (fields.first() !in setOf("OK 0", "OK 1")) reject("Firewall snapshot", value)
        val targets = fields.drop(1).map { entry ->
            val pair = entry.split(':')
            val chain = pair.getOrNull(0)?.toIntOrNull()
            val uid = pair.getOrNull(1)?.toIntOrNull()
            check(pair.size == 2 && (chain == 9 || chain == 12) && uid != null && uid >= 0) {
                "Firewall snapshot: malformed target entry"
            }
            checkNotNull(uid) to checkNotNull(chain)
        }.toSet()
        return Snapshot(fields.first() == "OK 1", targets)
    }

    fun acknowledgement(value: String, stage: String) {
        if (value != "OK") reject(stage, value)
    }

    fun chainState(value: String): Boolean = when (value) {
        "true" -> true
        "false" -> false
        else -> reject("Firewall chain readback", value)
    }

    fun rule(value: String): Int = value.toIntOrNull()?.takeIf { it == 0 || it == 2 }
        ?: reject("Firewall UID readback", value)
}
