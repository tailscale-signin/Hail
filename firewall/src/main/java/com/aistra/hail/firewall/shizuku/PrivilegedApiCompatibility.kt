package com.aistra.hail.firewall.shizuku

/** Only structural API failures are permanent for a binding; denied or dead calls remain distinct. */
internal object PrivilegedApiCompatibility {
    fun unavailable(failure: Throwable): Boolean {
        var cause: Throwable? = failure
        val seen = mutableSetOf<Throwable>()
        repeat(8) {
            val current = cause ?: return false
            if (!seen.add(current)) return false
            if (current is SecurityException || current is java.util.concurrent.CancellationException)
                return false
            if (current is LinkageError || current is NoSuchMethodException ||
                current is ClassNotFoundException || current is UnsupportedOperationException) return true
            cause = current.cause
        }
        return false
    }

    fun exception(failure: Throwable): IllegalStateException =
        IllegalStateException("Privileged API is unavailable for this binding " +
            "[UID_CAPABILITY_UNAVAILABLE] [SHIZUKU_API_LINKAGE]", failure)
}
