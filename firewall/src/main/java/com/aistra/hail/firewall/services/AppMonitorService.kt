package com.aistra.hail.firewall.services

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.profiles.ProfilesStore
import com.aistra.hail.firewall.privacy.FirewallNotificationPrivacy
import com.aistra.hail.firewall.receivers.NotificationActionReceiver
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.utils.UiUtils
import com.aistra.hail.firewall.utils.FirewallControlPresentation
import com.aistra.hail.firewall.utils.FirewallNotificationControls
import com.aistra.hail.firewall.ui.FirewallOperations
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

class AppMonitorService : Service() {

    companion object {
        const val CHANNEL_ID_SILENT = "app_monitor_channel_silent"
        const val CHANNEL_ID_LOUD = "app_monitor_channel_loud"
        const val FOREGROUND_NOTIFICATION_ID = 2001
        const val APP_INSTALL_NOTIFICATION_ID_BASE = 3000

        fun sync(context: Context) {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val intent = Intent(context, AppMonitorService::class.java)
            val wanted = prefs.getBoolean(MainActivity.KEY_APP_MONITOR_ENABLED, false) ||
                prefs.getBoolean(MainActivity.KEY_AUTO_FIREWALL_NEW_APPS, false) ||
                prefs.getBoolean(MainActivity.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION, false)
            if (wanted) context.startForegroundService(intent) else context.stopService(intent)
        }

        fun showNewAppNotification(context: Context, key: String) {
            val packageName = AppKey.packageOf(key)
            val pm = context.packageManager
            val appInfo = try {
                pm.getApplicationInfo(packageName, 0)
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
            val hasInternet = appInfo == null || pm.checkPermission(Manifest.permission.INTERNET, packageName) == PackageManager.PERMISSION_GRANTED

            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val notificationsEnabled = prefs.getBoolean(MainActivity.KEY_APP_MONITOR_ENABLED, false)
            val isFirewallEnabled = prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
            val firewallMode = FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
            val wasAutoFirewalled = hasInternet && FirewallUtils.applyNewAppPolicy(context, key)

            if (!notificationsEnabled && !wasAutoFirewalled) return

            val (actionText, action) = when {
                !hasInternet ->
                    context.getString(R.string.hail_fw_dismiss) to NotificationActionReceiver.ACTION_DISMISS
                !isFirewallEnabled ->
                    context.getString(R.string.hail_fw_add_to_selected_list) to NotificationActionReceiver.ACTION_ADD_TO_LIST
                wasAutoFirewalled ->
                    context.getString(R.string.hail_fw_allow_app) to NotificationActionReceiver.ACTION_ALLOW_AND_UNSELECT
                firewallMode == FirewallMode.WHITELIST ->
                    context.getString(R.string.hail_fw_allow_app) to NotificationActionReceiver.ACTION_WHITELIST_APP
                else ->
                    context.getString(R.string.hail_fw_firewall_app) to NotificationActionReceiver.ACTION_FIREWALL_APP
            }

            val notificationId = APP_INSTALL_NOTIFICATION_ID_BASE + key.hashCode()

            val actionIntent = Intent(context, NotificationActionReceiver::class.java).apply {
                this.action = action
                putExtra(NotificationActionReceiver.EXTRA_PACKAGE_NAME, AppKey.normalize(key))
                putExtra("notification_id", notificationId)
            }

            val pendingActionIntent = PendingIntent.getBroadcast(
                context,
                key.hashCode(),
                actionIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val openIntent = PendingIntent.getActivity(
                context,
                key.hashCode(),
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            createLoudChannel(context, notificationManager)
            FirewallNotificationPrivacy.withCurrentPolicy(context) { privateDetails ->
                val notification = NotificationCompat.Builder(context, CHANNEL_ID_LOUD)
                    .setContentIntent(openIntent)
                    .setContentTitle(if (privateDetails) context.getString(R.string.hail_fw_private_install_title)
                        else context.getString(R.string.hail_fw_new_app_installed, appInfo?.let { pm.getApplicationLabel(it).toString() } ?: packageName))
                    .setContentText(if (privateDetails) context.getString(R.string.hail_fw_private_install_summary)
                        else if (AppKey.isSecondary(key)) "$packageName · ${MultiUserApps.userLabel(context, AppKey.userIdOf(key))}" else packageName)
                    .setSubText(if (privateDetails || hasInternet) null else context.getString(R.string.hail_fw_app_info_internet_no))
                    .setSmallIcon(R.drawable.hail_fw_ic_quick_tile)
                    .setLargeIcon(if (privateDetails) null else appInfo?.let { UiUtils.drawableToBitmap(pm.getApplicationIcon(it)) })
                    .setVisibility(if (privateDetails) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
                    .addExtras(android.os.Bundle().apply {
                        putBoolean(FirewallNotificationPrivacy.EXTRA_DETAILS_HIDDEN, privateDetails)
                    })
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .addAction(0, actionText, pendingActionIntent)
                    .build()

                notificationManager.notify(notificationId, notification)
            }
        }

        private fun createLoudChannel(context: Context, manager: NotificationManager) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID_LOUD,
                    context.getString(R.string.hail_fw_app_installed_notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = context.getString(R.string.hail_fw_app_installed_notification_channel_description)
                    enableVibration(true)
                }
            )
        }
    }

    private lateinit var prefs: SharedPreferences
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (FirewallControlPresentation.changed(key) ||
            key == MainActivity.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION ||
            key == MainActivity.KEY_ACTIVE_PROFILE_ID ||
            key == FirewallNotificationPrivacy.KEY_HIDE_APP_DETAILS
        ) {
            updateForegroundNotification()
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_PACKAGE_ADDED) {
                val packageName = intent.data?.schemeSpecificPart ?: return
                if (!intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                    showNewAppNotification(context, packageName)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        createNotificationChannel()
        FirewallNotificationPrivacy.withCurrentPolicy(this) { privateDetails ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(FOREGROUND_NOTIFICATION_ID, createForegroundNotification(privateDetails), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(FOREGROUND_NOTIFICATION_ID, createForegroundNotification(privateDetails))
            }
        }

        val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addDataScheme("package")
        }
        registerReceiver(packageReceiver, filter)
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        serviceScope.launch { FirewallOperations.state.collect { updateForegroundNotification() } }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: Exception) {
        }
        try {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val silentName = getString(R.string.hail_fw_app_monitor_notification_channel_name)
        val silentDesc = getString(R.string.hail_fw_app_monitor_notification_channel_description)
        val silentChannel = NotificationChannel(CHANNEL_ID_SILENT, silentName, NotificationManager.IMPORTANCE_LOW).apply {
            description = silentDesc
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(silentChannel)

        createLoudChannel(this, notificationManager)
    }

    private fun createForegroundNotification(privateDetails: Boolean): Notification {
        val showFirewallStatus = prefs.getBoolean(MainActivity.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION, false)
        val state = FirewallControlPresentation.state(this, prefs)
        val profileName = if (privateDetails) null else ProfilesStore.activeProfileId(this)
            ?.let { ProfilesStore.getById(this, it)?.name }
        val title = if (showFirewallStatus) {
            FirewallControlPresentation.title(this, state)
        } else {
            getString(R.string.hail_fw_app_monitor_service)
        }

        val hint = if (showFirewallStatus) FirewallControlPresentation.detail(this, state)
            else getString(R.string.hail_fw_notification_hold_to_disable)
        val body = if (showFirewallStatus && profileName != null) {
            getString(R.string.hail_fw_notification_body_with_hint, profileName, hint)
        } else {
            hint
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID_SILENT)
            .setContentTitle(title)
            .setContentText(body)
            .setVisibility(if (privateDetails) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
            .setSmallIcon(R.drawable.hail_fw_ic_quick_tile)
            .setContentIntent(FirewallNotificationControls.open(this))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (showFirewallStatus) FirewallNotificationControls.add(this, prefs, builder)
        return builder.build()
    }

    private fun updateForegroundNotification() {
        try {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            FirewallNotificationPrivacy.withCurrentPolicy(this) { privateDetails ->
                notificationManager.notify(FOREGROUND_NOTIFICATION_ID, createForegroundNotification(privateDetails))
            }
        } catch (_: Exception) {
        }
    }
}
