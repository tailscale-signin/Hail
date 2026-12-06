package com.aistra.hail.privacy

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.privacy.FirewallNotificationPrivacy
import com.aistra.hail.firewall.profiles.ProfilesStore
import com.aistra.hail.firewall.services.AppMonitorService
import com.aistra.hail.firewall.ui.MainActivity as FirewallSettings
import com.aistra.hail.ui.main.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.aistra.hail.firewall.R as FirewallR

/** Verifies real notifications on the disposable CI device, without changing any UID rules. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class PrivacyNotificationSettingsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = context.getSharedPreferences(FirewallSettings.PREF_NAME, Context.MODE_PRIVATE)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val testTag = "hail-privacy-notification-test"
    private val privateId = 97401
    private val controlId = 97402
    private val installId = AppMonitorService.APP_INSTALL_NOTIFICATION_ID_BASE + context.packageName.hashCode()
    private var lastNotificationPost = 0L

    @Test fun optInRemovesOnlyIdentifyingAlertsAndNewInstallRetainsGenericControls() = fixture {
        postNotification { AppMonitorService.showNewAppNotification(context, context.packageName) }
        await("The original identifying install alert is posted") { active(installId) != null }
        assertTrue(active(installId)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(context.packageName))
        manager.createNotificationChannel(NotificationChannel(AppMonitorService.CHANNEL_ID_SILENT,
            "Privacy fixture controls", NotificationManager.IMPORTANCE_LOW))
        postNotification {
            manager.notify(testTag, controlId, NotificationCompat.Builder(context, AppMonitorService.CHANNEL_ID_SILENT)
                .setSmallIcon(FirewallR.drawable.hail_fw_ic_quick_tile).setContentTitle("Service controls").build())
        }
        postNotification {
            manager.notify(testTag, privateId, NotificationCompat.Builder(context, AppMonitorService.CHANNEL_ID_LOUD)
                .setSmallIcon(FirewallR.drawable.hail_fw_ic_quick_tile).setContentTitle("Private alert")
                .addExtras(android.os.Bundle().apply { putBoolean(FirewallNotificationPrivacy.EXTRA_DETAILS_HIDDEN, true) }).build())
        }
        await("Both non-identifying controls are present") { active(controlId, testTag) != null && active(privateId, testTag) != null }

        FirewallNotificationPrivacy.setHideAppDetails(context, true)
        await("Opt-in clears the old identifying alert") { active(installId) == null }
        assertNotNull("Service controls must be retained", active(controlId, testTag))
        assertNotNull("Already-private alerts must be retained", active(privateId, testTag))

        postNotification { AppMonitorService.showNewAppNotification(context, context.packageName) }
        await("The real new-app path posts a private alert") {
            active(installId)?.extras?.getBoolean(FirewallNotificationPrivacy.EXTRA_DETAILS_HIDDEN) == true
        }
        val notification = requireNotNull(active(installId))
        assertEquals(context.getString(FirewallR.string.hail_fw_private_install_title),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(context.getString(FirewallR.string.hail_fw_private_install_summary),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertNull("The installed app's icon must not identify it", notification.getLargeIcon())
        assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
        assertEquals(1, notification.actions.size)
        assertEquals(context.getString(FirewallR.string.hail_fw_add_to_selected_list), notification.actions.single().title.toString())
        assertNotNull(notification.actions.single().actionIntent)
        assertNotNull(notification.contentIntent)

        // Backup import writes preferences directly; the registered listener must clear stale alerts too.
        FirewallNotificationPrivacy.setHideAppDetails(context, false)
        assertFalse(FirewallNotificationPrivacy.hideAppDetails(context))
        postNotification { AppMonitorService.showNewAppNotification(context, context.packageName) }
        await("A non-private replacement is posted") {
            active(installId)?.extras?.getBoolean(FirewallNotificationPrivacy.EXTRA_DETAILS_HIDDEN) == false
        }
        assertTrue(active(installId)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(context.packageName))
        prefs.edit().putBoolean(FirewallNotificationPrivacy.KEY_HIDE_APP_DETAILS, true).commit()
        await("A restored privacy preference clears identifying alerts") { active(installId) == null }
        assertNotNull(active(controlId, testTag))
        assertNotNull(active(privateId, testTag))
    }

    @Test fun runningMonitorHidesProfileNameImmediatelyWithoutLosingFirewallActions() = fixture {
        val profileName = "Private fixture profile"
        val profile = ProfilesStore.create(context, profileName, emptySet(), FirewallMode.DEFAULT.name, "{}", false)
        ProfilesStore.setActiveProfileId(context, profile.id)
        prefs.edit().putBoolean(FirewallSettings.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION, true).commit()
        ActivityScenario.launch(MainActivity::class.java).use {
            context.startForegroundService(Intent(context, AppMonitorService::class.java))
            await("The monitor initially displays the configured profile", 20_000) {
                active(AppMonitorService.FOREGROUND_NOTIFICATION_ID)?.extras
                    ?.getCharSequence(Notification.EXTRA_TEXT)?.contains(profileName) == true
            }
            FirewallNotificationPrivacy.setHideAppDetails(context, true)
            await("The running monitor removes its profile details") {
                active(AppMonitorService.FOREGROUND_NOTIFICATION_ID)?.let { notification ->
                    notification.visibility == Notification.VISIBILITY_SECRET &&
                        notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.contains(profileName) == false
                } == true
            }
            val notification = requireNotNull(active(AppMonitorService.FOREGROUND_NOTIFICATION_ID))
            assertTrue("The generic monitor keeps its firewall control", notification.actions?.isNotEmpty() == true)
            assertTrue(notification.actions.all { it.actionIntent != null })
            assertNotNull(notification.contentIntent)
        }
    }

    private fun active(id: Int, tag: String? = null): Notification? =
        manager.activeNotifications.firstOrNull { it.id == id && it.tag == tag }?.notification

    private fun postNotification(post: () -> Unit) {
        // Android drops rapid replacement posts instead of delivering them later. Keep this
        // fixture's five events below that rate limit; still post and verify each one exactly once.
        val wait = 1_000L - (SystemClock.elapsedRealtime() - lastNotificationPost)
        if (wait > 0) SystemClock.sleep(wait)
        post()
        lastNotificationPost = SystemClock.elapsedRealtime()
    }

    private fun await(message: String, timeout: Long = 5_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!predicate() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        assertTrue(message, predicate())
    }

    private inline fun fixture(block: () -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        if (Build.VERSION.SDK_INT >= 33) assertEquals("CI must authorize Hail's own notifications",
            PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(manager.areNotificationsEnabled())
        val keys = listOf(FirewallNotificationPrivacy.KEY_HIDE_APP_DETAILS, FirewallSettings.KEY_APP_MONITOR_ENABLED,
            FirewallSettings.KEY_AUTO_FIREWALL_NEW_APPS, FirewallSettings.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION,
            FirewallSettings.KEY_FIREWALL_ENABLED, FirewallSettings.KEY_PROFILES, FirewallSettings.KEY_ACTIVE_PROFILE_ID)
        val before = keys.associateWith { prefs.all[it] }
        val hailPrefs = PreferenceManager.getDefaultSharedPreferences(context)
        val biometric = hailPrefs.all[HailData.BIOMETRIC_LOGIN]
        try {
            hailPrefs.edit().putBoolean(HailData.BIOMETRIC_LOGIN, false).commit()
            prefs.edit().putBoolean(FirewallSettings.KEY_APP_MONITOR_ENABLED, true)
                .putBoolean(FirewallSettings.KEY_AUTO_FIREWALL_NEW_APPS, false)
                .putBoolean(FirewallSettings.KEY_FIREWALL_ENABLED, false)
                .putBoolean(FirewallSettings.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION, false).commit()
            FirewallNotificationPrivacy.setHideAppDetails(context, false)
            block()
        } finally {
            context.stopService(Intent(context, AppMonitorService::class.java))
            manager.cancel(installId)
            manager.cancel(testTag, controlId)
            manager.cancel(testTag, privateId)
            prefs.edit().apply {
                for ((key, value) in before) when (value) {
                    is Boolean -> putBoolean(key, value)
                    is String -> putString(key, value)
                    else -> remove(key)
                }
            }.commit()
            hailPrefs.edit().apply {
                if (biometric is Boolean) putBoolean(HailData.BIOMETRIC_LOGIN, biometric) else remove(HailData.BIOMETRIC_LOGIN)
            }.commit()
        }
    }
}
