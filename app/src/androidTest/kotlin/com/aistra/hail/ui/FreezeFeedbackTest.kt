package com.aistra.hail.ui

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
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
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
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
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class FreezeFeedbackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val missing = "com.aistra.hail.testfixture.neverinstalled.feedback"

    private fun withMissingTargets(run: (ActivityScenario<MainActivity>) -> Unit) {
        val keys = listOf(HailData.WORKING_MODE, HailData.BIOMETRIC_LOGIN, HailData.AUTO_FREEZE_AFTER_LOCK,
            HailData.SKIP_FOREGROUND_APP, HailData.SKIP_NOTIFYING_APP, HailData.SKIP_WHILE_CHARGING)
        val original = preferences.all.filterKeys { it in keys }
        val saved = HailData.checkedList.toList()
        assertNull(HPackages.getApplicationInfoOrNull(missing))
        assertNull(HPackages.getApplicationInfoOrNull("$missing.second"))
        // Absent targets exercise result handling without changing installed apps.
        preferences.edit().apply {
            putString(HailData.WORKING_MODE, HailData.MODE_DEFAULT)
            keys.filterNot { it == HailData.WORKING_MODE }.forEach { putBoolean(it, false) }
        }.commit()
        instrumentation.runOnMainSync {
            HailData.checkedList.clear()
            HailData.checkedList.addAll(listOf(AppInfo(missing), AppInfo("$missing.second")))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use(run)
        } finally {
            WorkManager.getInstance(context).cancelUniqueWork(HailApi.ACTION_FREEZE_ALL).result.get(12, TimeUnit.SECONDS)
            instrumentation.runOnMainSync {
                HailData.checkedList.clear()
                HailData.checkedList.addAll(saved)
            }
            preferences.edit().apply {
                for (key in keys) when (val value = original[key]) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    else -> remove(key)
                }
            }.commit()
            device.pressHome()
        }
    }

    private fun assertQuietAction(scenario: ActivityScenario<MainActivity>, action: String,
        external: Boolean = false, origin: String? = null, deepLink: Boolean = false) {
        val target = if (external) ApiActivity::class.java else InternalActionActivity::class.java
        val request = if (deepLink) Intent(Intent.ACTION_VIEW, Uri.parse("hail://freeze_auto")) else Intent(action)
        request.setClass(context, target).putExtra(HailData.KEY_PACKAGE, missing)
        if (origin != null) request.putExtra(HailApi.EXTRA_ORIGIN, origin)
        val auto = action == HailApi.ACTION_FREEZE_AUTO
        val manager = WorkManager.getInstance(context)
        val oldWork = if (auto) manager.getWorkInfosForUniqueWork(HailApi.ACTION_FREEZE_ALL)
            .get(12, TimeUnit.SECONDS).map { it.id }.toSet() else emptySet()
        val lifecycle = ActivityLifecycleMonitorRegistry.getInstance()
        val launched = AtomicReference<ApiActivity?>()
        val destroyed = CountDownLatch(1)
        var completedAction = false
        val observer = ActivityLifecycleCallback { activity, stage ->
            if (activity is ApiActivity) {
                if (stage == Stage.PRE_ON_CREATE && activity.javaClass == target &&
                    activity.intent.action == request.action && activity.intent.getStringExtra(HailData.KEY_PACKAGE) == missing) {
                    launched.compareAndSet(null, activity)
                }
                if (activity === launched.get() && stage == Stage.DESTROYED) destroyed.countDown()
            }
        }
        try {
            instrumentation.runOnMainSync { lifecycle.addLifecycleCallback(observer) }
            // Observe actual toast events throughout the request; a finished transparent
            // Activity can leave a toast that a hierarchy query would miss.
            try {
                val unexpected = instrumentation.uiAutomation.executeAndWaitForEvent({
                    scenario.onActivity { it.startActivity(request) }
                    if (external && !auto) {
                        assertTrue("Unrelated external actions retain consent", device.wait(
                            Until.hasObject(By.text(context.getString(R.string.external_action))), 12_000))
                        assertEquals("No action before consent", 1L, destroyed.count)
                        requireNotNull(device.findObject(By.text(context.getString(R.string.action_continue)))).click()
                    }
                    assertTrue("Package-state actions finish without a result screen or auto-freeze prompt",
                        destroyed.await(12, TimeUnit.SECONDS))
                    assertNotNull("The intended API Activity was observed", launched.get())
                    if (auto) {
                        val deadline = SystemClock.elapsedRealtime() + 15_000
                        var completed = false
                        while (!completed && SystemClock.elapsedRealtime() < deadline) {
                            completed = manager.getWorkInfosForUniqueWork(HailApi.ACTION_FREEZE_ALL).get(12, TimeUnit.SECONDS)
                                .any { it.id !in oldWork && it.state in setOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED) }
                            if (!completed) SystemClock.sleep(100)
                        }
                        assertTrue("Auto-freeze was enqueued and executed without confirmation", completed)
                    }
                    assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "nav_home")), 12_000))
                    assertFalse(device.wait(Until.hasObject(By.res(context.packageName, "snackbar_text")), 1_000))
                    assertFalse(device.hasObject(By.text(context.getString(R.string.external_action))))
                    assertFalse(device.hasObject(By.text(context.getString(R.string.action_needs_attention))))
                    assertFalse(device.hasObject(By.res(context.packageName, "action_feedback_message")))
                    completedAction = true
                }, { event ->
                    event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                        (event.packageName?.toString() == context.packageName || event.className?.toString() == "android.widget.Toast")
                }, 1_000)
                val message = unexpected.text.joinToString()
                @Suppress("DEPRECATION")
                unexpected.recycle()
                fail("Unexpected result toast or notification: $message")
            } catch (timeout: TimeoutException) {
                // Only the absence of an event is expected. A timed-out action/work query fails.
                if (!completedAction) throw timeout
            }
        } finally {
            instrumentation.runOnMainSync {
                lifecycle.removeLifecycleCallback(observer)
                launched.get()?.takeUnless { it.isDestroyed || it.isFinishing }?.finish()
            }
        }
    }

    @Test fun missingSingleFreezeFinishesWithoutResultFeedback() = withMissingTargets {
        assertQuietAction(it, HailApi.ACTION_FREEZE)
    }

    @Test fun missingBatchFreezeFinishesWithoutResultFeedback() = withMissingTargets {
        assertQuietAction(it, HailApi.ACTION_FREEZE_ALL)
    }

    @Test fun externalFreezeKeepsConsentAndFinishesWithoutResultFeedback() = withMissingTargets {
        assertQuietAction(it, HailApi.ACTION_FREEZE, external = true)
    }

    @Test fun missingSingleAndBatchUnfreezeFinishWithoutResultFeedback() = withMissingTargets {
        assertQuietAction(it, HailApi.ACTION_UNFREEZE)
        assertQuietAction(it, HailApi.ACTION_UNFREEZE_ALL)
    }

    @Test fun shortcutBulkUnfreezeFinishesWithoutResultFeedback() = withMissingTargets {
        assertQuietAction(it, HailApi.ACTION_UNFREEZE_ALL, origin = HailApi.SHORTCUT)
    }

    @Test fun autoFreezeExecutesWithoutConfirmationOrResultFeedback() = withMissingTargets {
        assertQuietAction(it, HailApi.ACTION_FREEZE_AUTO, external = true)
        assertQuietAction(it, HailApi.ACTION_FREEZE_AUTO, external = true, deepLink = true)
    }
}
