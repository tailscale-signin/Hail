package com.aistra.hail.firewall.automation

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.aistra.hail.firewall.receivers.AppInstalledReceiver
import com.aistra.hail.firewall.receivers.FirewallControlReceiver
import com.aistra.hail.firewall.receivers.ProfileControlReceiver
import com.aistra.hail.firewall.ui.MainActivity

/** The only exported command entry point. All underlying command receivers are non-exported. */
class FirewallAutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val accepted = runCatching {
            if (Build.VERSION.SDK_INT < 30) return@runCatching false
            val prefix = "${context.packageName}.firewall."
            val operation = intent.action?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
                ?: return@runCatching false
            if (operation !in setOf("CONTROL", "PROFILE", "APP_INSTALLED")) return@runCatching false
            val extras = intent.extras ?: return@runCatching false
            @Suppress("DEPRECATION")
            val token = extras.get(FirewallAutomationPolicy.EXTRA_TOKEN) as? String
            if (!FirewallAutomationAccess.isAuthorized(context, token)) return@runCatching false
            val values = mutableMapOf<String, Any?>()
            for (key in listOf("state", "apps", "profile", "profile_id", "force_enable")) {
                @Suppress("DEPRECATION")
                if (extras.containsKey(key)) values[key] = extras.get(key)
            }
            val request = FirewallAutomationPolicy.parse(operation, values) ?: return@runCatching false
            val internal = when (request) {
                is FirewallAutomationPolicy.Request.Control -> Intent(context, FirewallControlReceiver::class.java).apply {
                    action = MainActivity.ACTION_FIREWALL_CONTROL
                    putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, request.enabled)
                    request.apps?.let { putExtra(MainActivity.EXTRA_PACKAGES_CSV, it.joinToString(",")) }
                }
                is FirewallAutomationPolicy.Request.Profile -> Intent(context, ProfileControlReceiver::class.java).apply {
                    action = MainActivity.ACTION_PROFILE_CONTROL
                    request.id?.let { putExtra(MainActivity.EXTRA_PROFILE_ID, it) }
                    request.name?.let { putExtra(MainActivity.EXTRA_PROFILE_NAME, it) }
                    putExtra(ProfileControlReceiver.EXTRA_FORCE_ENABLE, request.forceEnable)
                }
                is FirewallAutomationPolicy.Request.Installed -> Intent(context, AppInstalledReceiver::class.java).apply {
                    action = MainActivity.ACTION_APP_INSTALLED
                    putExtra(MainActivity.EXTRA_PACKAGES_CSV, request.apps.joinToString(","))
                }
            }
            // Only validated fields cross the boundary. In particular, no access key,
            // caller-supplied component, flags, or internal automation flags are forwarded.
            context.sendBroadcast(internal)
            true
        }.getOrDefault(false)
        if (isOrderedBroadcast) {
            resultCode = if (accepted) Activity.RESULT_OK else Activity.RESULT_CANCELED
            resultData = if (accepted) "accepted" else "rejected"
        }
    }
}
