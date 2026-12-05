package com.aistra.hail.firewall.firewall

/** Every response is tied to its requested UID/chain; a missing or reordered entry cannot be success. */
internal object FirewallRuleBatchReply {
    fun decode(value: String?, targets: List<Pair<Int, Int>>): List<Result<Int>> {
        val fields = value?.trim()?.split(';').orEmpty()
        if (fields.size != targets.size) return targets.map {
            Result.failure(IllegalStateException("UID batch reply count does not match the request [UID_BATCH_REPLY_UNCERTAIN]"))
        }
        return targets.mapIndexed { index, (uid, chain) ->
            FirewallBackendReply.capture {
                val entry = fields[index]
                val key = "$chain:$uid"
                if (entry.startsWith("Error $key ")) error(entry.substringAfter("Error $key ").take(512))
                check(entry.startsWith("OK $key ")) { "UID batch reply target does not match the request [UID_BATCH_REPLY_UNCERTAIN]" }
                entry.removePrefix("OK $key ").toIntOrNull()?.takeIf { it == 0 || it == 2 }
                    ?: error("UID batch reply rule is invalid [UID_BATCH_REPLY_UNCERTAIN]")
            }
        }
    }
}
