package com.aistra.hail.app

/** A prerequisite package-state change failed; callers keep its details in diagnostics. */
class FreezeActionException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
