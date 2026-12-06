package com.aistra.hail.privacy

import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.view.WindowManager
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.app.BackupContent
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class PrivacySecuritySettingsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

    @Test fun savedUnlockRequirementFailsClosedWhenAndroidCannotSupplyLockState() = withPreferences {
        val unavailable = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.KEYGUARD_SERVICE) null else super.getSystemService(name)
        }
        prefs.edit().remove(HailPrivacySettings.REQUIRE_DEVICE_UNLOCK).commit()
        assertFalse(HailPrivacySettings.requireDeviceUnlock(context))
        assertTrue(HailPrivacySettings.mayOpenApp(unavailable))

        HailPrivacySettings.setRequireDeviceUnlock(context, true)
        assertTrue(HailPrivacySettings.requireDeviceUnlock(context))
        assertFalse(HailPrivacySettings.mayOpenApp(unavailable))

        HailPrivacySettings.setRequireDeviceUnlock(context, false)
        assertTrue(HailPrivacySettings.mayOpenApp(unavailable))
    }

    @Test fun recentsPreferenceChangesTheExistingMainTaskAndSurvivesRecreation() = withPreferences {
        prefs.edit().putBoolean(HailData.BIOMETRIC_LOGIN, false)
            .putBoolean(HailPrivacySettings.HIDE_FROM_RECENTS, false).commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(mainTaskExcluded(activity))
                HailPrivacySettings.setHideFromRecents(activity, true)
                assertTrue(mainTaskExcluded(activity))
                assertFalse(activity.isFinishing)
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertTrue(mainTaskExcluded(activity))
                HailPrivacySettings.setHideFromRecents(activity, false)
                assertFalse(mainTaskExcluded(activity))
                assertFalse(activity.isFinishing)
                assertTrue("Disabling Recents exclusion must preserve capture protection",
                    activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
        }
    }

    @Test fun privacySettingsRoundTripWithoutDeviceStateOrAuthenticationReceipts() {
        val settings = mapOf<String, Any>(HailPrivacySettings.REQUIRE_DEVICE_UNLOCK to true,
            HailPrivacySettings.HIDE_FROM_RECENTS to true)
        val portable = BackupContent.portableSettings(settings + mapOf(
            "privacy_device_unlocked" to true, "privacy_task_id" to 42, HailData.BIOMETRIC_LOGIN to true))
        assertEquals(settings, portable)
        val output = ByteArrayOutputStream().also {
            BackupContent(emptyList(), listOf("All" to 0), portable).writeTo(it)
        }
        assertEquals(settings, BackupContent.readFrom(ByteArrayInputStream(output.toByteArray())).settings)
        for (key in settings.keys) {
            assertTrue("Malformed security settings must reject a backup, never coerce to enabled",
                runCatching { BackupContent.portableSettings(mapOf(key to "true")) }.isFailure)
        }
    }

    private fun mainTaskExcluded(activity: MainActivity): Boolean {
        val tasks = (activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).appTasks
        @Suppress("DEPRECATION")
        val task = tasks.mapNotNull { it.taskInfo }.single { it.id == activity.taskId }
        return task.baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0
    }

    private inline fun withPreferences(block: () -> Unit) {
        val keys = listOf(HailPrivacySettings.REQUIRE_DEVICE_UNLOCK, HailPrivacySettings.HIDE_FROM_RECENTS,
            HailData.BIOMETRIC_LOGIN)
        val before = keys.associateWith { prefs.all[it] }
        try { block() }
        finally {
            prefs.edit().apply {
                for ((key, value) in before) {
                    if (value is Boolean) putBoolean(key, value) else remove(key)
                }
            }.commit()
            HailPrivacySettings.applyRecentsPrivacy(context)
        }
    }
}
