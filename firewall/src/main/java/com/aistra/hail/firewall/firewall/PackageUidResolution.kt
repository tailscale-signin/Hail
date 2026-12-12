package com.aistra.hail.firewall.firewall

/** Absence is affirmative package-manager evidence, never a failed or malformed lookup. */
internal sealed interface PackageUidResolution {
    data class Installed(val uid: Int) : PackageUidResolution
    data object NotInstalled : PackageUidResolution
    data object Unavailable : PackageUidResolution

    companion object {
        fun fromReply(reply: String?, user: Int): PackageUidResolution {
            if (user < 0) return Unavailable
            val value = reply?.trim().orEmpty()
            val uid = value.toIntOrNull()
            if (uid != null) return if (uid >= 0 && uid / 100_000 == user) Installed(uid) else Unavailable
            // Recognize only this helper's explicit absent-install result. Binder,
            // permission, and protocol errors must retain the requested target.
            // Older helpers used one error for both absence and a wrong-user UID;
            // that ambiguous response remains unavailable, never proof of absence.
            return if (value == "Error: PACKAGE_NOT_INSTALLED [PACKAGE_NOT_INSTALLED]")
                NotInstalled else Unavailable
        }
    }
}
