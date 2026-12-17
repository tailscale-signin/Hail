package com.aistra.hail.utils

/** Caller details cannot replace the trace identity, ordering, or operation clock. */
internal object DecisionLogFields {
    private val reserved = setOf("time", "session", "seq", "operation", "elapsedms", "source", "action",
        "mode", "androiduser", "step", "package", "version", "build", "buildcommit", "bootcount",
        "backendepochatstart", "backendepochatcompletion", "evidencescope", "failures", "omittedfailures")

    fun bounded(fields: Array<out Pair<String, Any?>>, summary: Boolean = false): List<Pair<String, Any?>> {
        val values = linkedMapOf<String, Any?>()
        for ((name, value) in fields.take(if (summary) 24 else 64)) {
            val key = name.take(80)
            if (key.isEmpty() || key.lowercase() in reserved || key in values) continue
            values[key] = when (value) {
                null, is Boolean, is Byte, is Short, is Int, is Long, is Float, is Double -> value
                else -> value.toString().take(if (summary) 128 else 600)
            }
        }
        return values.toList()
    }
}
