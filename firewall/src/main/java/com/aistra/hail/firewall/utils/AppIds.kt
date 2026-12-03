package com.aistra.hail.firewall.utils

object AppIds {

    const val PER_USER_RANGE = 100_000
    private const val FIRST_SYSTEM_APPLICATION_UID = 1_000
    private const val FIRST_APPLICATION_UID = 10_000
    private const val UNKNOWN_UID = -1

    fun appIdOf(uid: Int): Int = uid % PER_USER_RANGE

    fun isBlockable(uid: Int): Boolean =
        uid == UNKNOWN_UID || appIdOf(uid) >= FIRST_SYSTEM_APPLICATION_UID

    fun isSystemUid(uid: Int): Boolean =
        uid >= 0 && appIdOf(uid) in FIRST_SYSTEM_APPLICATION_UID until FIRST_APPLICATION_UID
}
