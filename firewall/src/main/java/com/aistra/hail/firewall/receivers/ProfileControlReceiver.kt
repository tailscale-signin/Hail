package com.aistra.hail.firewall.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.profiles.ProfilesStore
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.widgets.FirewallWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProfileControlReceiver : BroadcastReceiver() {

    companion object {
        const val EXTRA_FORCE_ENABLE = "force_enable"
        // Set only by internal tile/widget actions; the external automation boundary
        // does not forward caller-supplied internal flags.
        const val EXTRA_USER_ACTION = "com.aistra.hail.firewall.EXTRA_PROFILE_USER_ACTION"
        private const val TAG = "ProfileControl"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MainActivity.ACTION_PROFILE_CONTROL) return

        val name = intent.getStringExtra(MainActivity.EXTRA_PROFILE_NAME)
        val id = intent.getStringExtra(MainActivity.EXTRA_PROFILE_ID)
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val profile = when {
                    !id.isNullOrBlank() -> ProfilesStore.getById(context, id)
                    !name.isNullOrBlank() -> ProfilesStore.getByName(context, name)
                    else -> null
                }

                if (profile == null) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.hail_fw_profile_not_found, name ?: id ?: ""),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@launch
                }

                val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                val wasRequested = ManualFirewallState.intent(prefs)

                ProfilesStore.writeSelectionFromProfile(context, profile)

                val autoEnable = prefs.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_PROFILE_ACTIVATE, false)
                val forceEnable = intent.getBooleanExtra(EXTRA_FORCE_ENABLE, false)
                val explicitEnable = forceEnable && intent.getBooleanExtra(EXTRA_USER_ACTION, false)

                if (wasRequested || autoEnable || forceEnable) {
                    val enableIntent = Intent(context, FirewallControlReceiver::class.java).apply {
                        action = MainActivity.ACTION_FIREWALL_CONTROL
                        putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, true)
                        putExtra(FirewallControlReceiver.EXTRA_AUTOMATION_EVENT, !explicitEnable)
                        addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                    }
                    context.sendBroadcast(enableIntent)
                } else {
                    val updateIntent = Intent(context, FirewallWidgetProvider::class.java).apply {
                        action = MainActivity.ACTION_FIREWALL_STATE_CHANGED
                    }
                    context.sendBroadcast(updateIntent)
                }

                val message = if (!wasRequested && explicitEnable) {
                    context.getString(R.string.hail_fw_profile_switched_firewall_on, profile.name)
                } else {
                    context.getString(R.string.hail_fw_profile_switched, profile.name)
                }

                withContext(Dispatchers.Main) {
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                android.util.Log.e(TAG, "Failed to activate profile", t)
            } finally {
                pending.finish()
            }
        }
    }
}
