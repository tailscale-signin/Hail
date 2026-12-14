package com.aistra.hail.utils

/** Android/OEM APIs may return a List directly or a parcelled slice. Never turn an unknown type into empty inventory. */
internal object PrivilegedInventory {
    fun list(value: Any?, unwrap: (Any) -> Any?): List<*> = try {
        when (value) {
            is List<*> -> value
            null -> throw IllegalStateException("Privileged inventory returned no result")
            else -> unwrap(value) as? List<*>
                ?: throw IllegalStateException("Unsupported privileged inventory container: ${value.javaClass.name}")
        }
    } catch (error: LinkageError) {
        throw UnsupportedOperationException("Privileged inventory API is incompatible with this Android build", error)
    }

    fun <T> call(block: () -> T): T = try { block() } catch (error: LinkageError) {
        throw UnsupportedOperationException("Privileged API linkage changed on this Android build", error)
    }
}
