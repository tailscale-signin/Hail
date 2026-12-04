package com.aistra.hail.ui

import android.content.Intent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.FreezeResult
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.api.ApiActivity
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.utils.HPackages
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class FreezeFeedbackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val missing = "com.aistra.hail.testfixture.neverinstalled.feedback"

    private fun withMissingTargets(run: (ActivityScenario<MainActivity>) -> Unit) {
        val originalMode = preferences.getString(HailData.WORKING_MODE, null)
        val hadBiometric = preferences.contains(HailData.BIOMETRIC_LOGIN)
        val originalBiometric = HailData.biometricLogin
        val saved = HailData.checkedList.toList()
        assertNull(HPackages.getApplicationInfoOrNull(missing))
        assertNull(HPackages.getApplicationInfoOrNull("$missing.second"))
        // These absent names exercise result handling without changing any installed package.
        preferences.edit().putString(HailData.WORKING_MODE, HailData.MODE_DEFAULT)
            .putBoolean(HailData.BIOMETRIC_LOGIN, false).commit()
        instrumentation.runOnMainSync {
            HailData.checkedList.clear()
            HailData.checkedList.addAll(listOf(AppInfo(missing), AppInfo("$missing.second")))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use(run)
        } finally {
            instrumentation.runOnMainSync {
                HailData.checkedList.clear()
                HailData.checkedList.addAll(saved)
            }
            preferences.edit().putString(HailData.WORKING_MODE, originalMode).apply {
                if (hadBiometric) putBoolean(HailData.BIOMETRIC_LOGIN, originalBiometric)
                else remove(HailData.BIOMETRIC_LOGIN)
            }.commit()
            device.pressHome()
        }
    }

    private fun assertQuietFreeze(
        scenario: ActivityScenario<MainActivity>, action: String, external: Boolean = false
    ) {
        val target = if (external) ApiActivity::class.java else InternalActionActivity::class.java
        val request = Intent(context, target).setAction(action)
            .putExtra(HailData.KEY_PACKAGE, missing)
        val message = context.resources.getQuantityString(R.plurals.apps_frozen_count, 0, 0)
        val lifecycle = ActivityLifecycleMonitorRegistry.getInstance()
        val launched = AtomicReference<ApiActivity?>()
        val destroyed = CountDownLatch(1)
        val observer = ActivityLifecycleCallback { activity, stage ->
            if (activity is ApiActivity) {
                if (stage == Stage.PRE_ON_CREATE && activity.javaClass == target &&
                    activity.intent.action == action && activity.intent.getStringExtra(HailData.KEY_PACKAGE) == missing) {
                    launched.compareAndSet(null, activity)
                }
                if (activity === launched.get() && stage == Stage.DESTROYED) destroyed.countDown()
            }
        }
        try {
            instrumentation.runOnMainSync { lifecycle.addLifecycleCallback(observer) }
            // A short system toast can disappear before a hierarchy query. Capture its actual
            // accessibility event while still requiring the exact count-only message.
            val event = instrumentation.uiAutomation.executeAndWaitForEvent({
                scenario.onActivity { it.startActivity(request) }
                if (external) {
                    assertTrue("External API requests must still require consent", device.wait(
                        Until.hasObject(By.text(context.getString(R.string.external_action))), 12_000))
                    assertEquals("The request must not finish before consent", 1L, destroyed.count)
                    requireNotNull(device.findObject(By.text(context.getString(R.string.action_continue)))).click()
                }
            }, { event ->
                event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                    event.text.any { it.toString() == message }
            }, 12_000)
            assertTrue(event.text.any { it.toString() == message })
            @Suppress("DEPRECATION")
            event.recycle()
            assertTrue("A failed freeze must finish instead of opening a result screen",
                destroyed.await(12, TimeUnit.SECONDS))
            assertNotNull("The intended API activity was observed", launched.get())
            assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "nav_home")), 12_000))
            assertFalse(device.hasObject(By.text(context.getString(R.string.action_needs_attention))))
            assertFalse(device.hasObject(By.res(context.packageName, "action_feedback_message")))
        } finally {
            instrumentation.runOnMainSync {
                lifecycle.removeLifecycleCallback(observer)
                launched.get()?.takeUnless { it.isDestroyed || it.isFinishing }?.finish()
            }
        }
    }

    @Test fun missingSingleFreezeShowsZeroAndFinishesWithoutAnErrorScreen() = withMissingTargets {
        assertQuietFreeze(it, HailApi.ACTION_FREEZE)
    }

    @Test fun missingBatchFreezeShowsZeroAndFinishesWithoutAnErrorScreen() = withMissingTargets {
        assertQuietFreeze(it, HailApi.ACTION_FREEZE_ALL)
    }

    @Test fun externalFreezeKeepsConsentAndThenOnlyShowsTheCount() = withMissingTargets {
        assertQuietFreeze(it, HailApi.ACTION_FREEZE, external = true)
    }

    @Test fun unfreezeFeedbackRequiresMultipleChangedAppsAndNonShortcutOrigin() = withMissingTargets { scenario ->
        val anchorId = android.R.id.content
        val result = FreezeResult(
            changed = setOf("first.app", "second.app", "retained.setting"),
            unchanged = setOf("already.unfrozen"), missing = setOf("missing.app"),
            failed = setOf("failed.app"), retainedSettings = setOf("retained.setting")
        )
        val twoMessage = context.resources.getQuantityString(R.plurals.apps_unfrozen_count, 2, 2)
        assertEquals(2, result.newlyUnfrozenCount)
        scenario.onActivity { host ->
            val anchor = host.findViewById<View>(anchorId)
            FreezeFeedback.showUnfrozen(0, anchor)
            FreezeFeedback.showUnfrozen(1, anchor)
            FreezeFeedback.showUnfrozen(result, anchor, HailApi.WIDGET)
            FreezeFeedback.showUnfrozen(result, anchor, HailApi.SHORTCUT)
        }
        instrumentation.waitForIdleSync()
        assertFalse(device.wait(Until.hasObject(By.res(context.packageName, "snackbar_text")), 1000))
        scenario.onActivity { host ->
            FreezeFeedback.showUnfrozen(result, host.findViewById<View>(anchorId))
        }
        val overlay = requireNotNull(device.wait(Until.findObject(
            By.res(context.packageName, "snackbar_text").text(twoMessage)), 4000))
        assertEquals(twoMessage, overlay.text)
        assertTrue(device.wait(Until.gone(By.res(context.packageName, "snackbar_text").text(twoMessage)), 8000))
    }

    @Test fun partialAndRepeatedFreezeCountNewlyFrozenAppsOnly() = withMissingTargets { scenario ->
        val partial = FreezeResult(
            changed = setOf("newly.frozen", "repaired.frozen", "retained.changed"),
            unchanged = setOf("already.frozen", "retained.unchanged"),
            missing = setOf("unknown.package"), failed = setOf("denied.package"),
            notInstalled = setOf("absent.package"),
            retainedSettings = setOf("retained.changed", "retained.unchanged"),
            previouslyFrozen = setOf("already.frozen", "repaired.frozen"),
            failureMessage = "Detailed failure text must not enter the completion overlay",
            failureReasons = mapOf("denied.package" to "Backend refused the change")
        )
        val repeated = partial.copy(
            changed = emptySet(),
            unchanged = partial.changed + partial.unchanged
        )
        assertEquals(3, partial.confirmedInstalledCount)
        assertEquals(3, repeated.confirmedInstalledCount)
        val twoNew = partial.copy(changed = partial.changed + "another.newly.frozen")
        for ((result, count) in listOf(partial to 1, repeated to 0, twoNew to 2)) {
            assertEquals(count, result.newlyFrozenCount)
            val message = context.resources.getQuantityString(R.plurals.apps_frozen_count, count, count)
            scenario.onActivity { host ->
                FreezeFeedback.show(result, host.findViewById<View>(android.R.id.content))
            }
            val overlay = requireNotNull(device.wait(Until.findObject(
                By.res(context.packageName, "snackbar_text").text(message)), 4_000))
            assertEquals(message, overlay.text)
            assertFalse(device.hasObject(By.text(context.getString(R.string.action_needs_attention))))
            assertFalse(device.hasObject(By.res(context.packageName, "action_feedback_message")))
            assertTrue("The count overlay must dismiss by itself", device.wait(Until.gone(
                By.res(context.packageName, "snackbar_text").text(message)), 8_000))
        }
    }
}
