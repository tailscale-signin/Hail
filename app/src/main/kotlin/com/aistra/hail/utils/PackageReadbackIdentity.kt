package com.aistra.hail.utils

/** For results of an installed-only, current-user query. OEM FLAG_INSTALLED bits are not authoritative. */
internal object PackageReadbackIdentity {
    fun matches(requested: String, observed: String?, uid: Int?, user: Int): Boolean =
        observed == requested && uid != null && uid >= 0 && user >= 0 && uid / 100000 == user
}
