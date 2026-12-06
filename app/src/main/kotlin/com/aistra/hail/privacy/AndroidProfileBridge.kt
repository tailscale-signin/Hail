package com.aistra.hail.privacy

import android.content.Context
import android.os.Build
import android.os.UserManager

data class AndroidProfileSnapshot(
    val accessibleProfileCount: Int?,
    val currentProfileManaged: Boolean?,
    val privateSpacePlatformAvailable: Boolean
)

/** Public profile metadata only; this bridge does not enumerate apps or hidden profiles. */
object AndroidProfileBridge {
    fun snapshot(context: Context): AndroidProfileSnapshot {
        val manager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        val count = try { manager?.userProfiles?.size } catch (_: RuntimeException) { null }
        val managed = if (Build.VERSION.SDK_INT >= 24) {
            try { manager?.isManagedProfile } catch (_: RuntimeException) { null }
        } else null
        return AndroidProfileSnapshot(count, managed, Build.VERSION.SDK_INT >= 35)
    }
}
