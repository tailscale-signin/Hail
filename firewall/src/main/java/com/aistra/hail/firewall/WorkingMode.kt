package com.aistra.hail.firewall

import android.content.Context
import com.aistra.hail.firewall.ui.MainActivity

enum class WorkingMode(val icon: Int) {
    SHIZUKU(R.drawable.hail_fw_ic_shizuku),
    LADB(R.drawable.hail_fw_adb_24px),
    ROOT(R.drawable.hail_fw_hashtag_24px),
    VPN(R.drawable.hail_fw_ic_picon_vpn_key);

    companion object {
        fun of(context: Context): WorkingMode = fromName(
            context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE).getString(MainActivity.KEY_WORKING_MODE, null)
        )

        fun fromName(name: String?): WorkingMode {
            return try {
                if (name == null) SHIZUKU else valueOf(name)
            } catch (e: Exception) {
                SHIZUKU
            }
        }
    }
}
