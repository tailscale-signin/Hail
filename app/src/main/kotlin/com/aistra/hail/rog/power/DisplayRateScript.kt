package com.aistra.hail.rog.power

/** Read or compare-and-set both Android refresh-rate limits in one privileged command. */
internal object DisplayRateScript {
    const val ABSENT = "<absent>"
    val keys = listOf("min_refresh_rate", "peak_refresh_rate")
    private val rate = Regex("[0-9]{1,4}(\\.[0-9]{1,8})?")

    data class Change(val expected: String, val target: String)

    private fun report(key: String) = "printf '$key=%s\\n' \"\$(settings --user 0 get system $key)\""
    fun read(): String = "set -e\n" + keys.joinToString("\n", transform = ::report)

    /** A value that changed after it was read is left alone. The caller checks the reported result. */
    fun write(changes: Map<String, Change>): String {
        require(changes.isNotEmpty() && changes.keys.all { it in keys })
        return "set -e\n" + changes.entries.joinToString("\n") { (key, change) ->
            require(listOf(change.expected, change.target).all { it == ABSENT || rate.matches(it) }) { "Unsupported $key" }
            val expected = if (change.expected == ABSENT) "null" else change.expected
            val write = if (change.target == ABSENT) "settings --user 0 delete system $key >/dev/null"
                else "settings --user 0 put system $key ${change.target}"
            "if [ \"\$(settings --user 0 get system $key)\" = '$expected' ]; then $write; fi\n" + report(key)
        }
    }

    /** Missing, repeated or non-numeric values are left out, so they cannot confirm or restore anything. */
    fun parse(output: String): Map<String, String> = output.lineSequence()
        .map { it.trim().split('=', limit = 2) }
        .filter { it.size == 2 && it[0] in keys }
        .groupBy({ it[0] }, { it[1].trim() })
        .mapNotNull { (key, values) ->
            val value = values.singleOrNull() ?: return@mapNotNull null
            when {
                value == "null" -> key to ABSENT
                rate.matches(value) -> key to value
                else -> null
            }
        }.toMap()
}
