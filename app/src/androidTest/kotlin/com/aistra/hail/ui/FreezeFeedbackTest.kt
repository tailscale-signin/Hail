package com.aistra.hail.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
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

    private fun assertActionFeedback(scenario: ActivityScenario<MainActivity>, action: String,
        frozenCount: Int? = null,
        external: Boolean = false, origin: String? = null, deepLink: Boolean = false,
        requestedPackage: String = missing, failed: Boolean = false) {
        val target = if (external) ApiActivity::class.java else InternalActionActivity::class.java
        val request = if (deepLink) {
            val path = when (action) {
                HailApi.ACTION_FREEZE -> "freeze"
                HailApi.ACTION_UNFREEZE -> "unfreeze"
                HailApi.ACTION_FREEZE_AUTO -> "freeze_auto"
                else -> error("No deep-link fixture for $action")
            }
            Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("hail").authority(path)
                .appendQueryParameter(HailData.KEY_PACKAGE, requestedPackage).build())
        } else Intent(action)
        request.setClass(context, target).putExtra(HailData.KEY_PACKAGE, requestedPackage)
        if (origin != null) request.putExtra(HailApi.EXTRA_ORIGIN, origin)
        val auto = action == HailApi.ACTION_FREEZE_AUTO
        val manager = WorkManager.getInstance(context)
        val oldWork = if (auto) manager.getWorkInfosForUniqueWork(HailApi.ACTION_FREEZE_ALL)
            .get(12, TimeUnit.SECONDS).map { it.id }.toSet() else emptySet()
        val lifecycle = ActivityLifecycleMonitorRegistry.getInstance()
        val launched = AtomicReference<ApiActivity?>()
        val destroyed = CountDownLatch(1)
        val observer = ActivityLifecycleCallback { activity, stage ->
            if (activity is ApiActivity) {
                if (stage == Stage.PRE_ON_CREATE && activity.javaClass == target &&
                    activity.intent.action == request.action && activity.intent.getStringExtra(HailData.KEY_PACKAGE) == requestedPackage) {
                    launched.compareAndSet(null, activity)
                }
                if (activity === launched.get() && stage == Stage.DESTROYED) destroyed.countDown()
            }
        }
        try {
            instrumentation.runOnMainSync { lifecycle.addLifecycleCallback(observer) }
            val messages = captureResultToastTextElements(instrumentation, context.packageName) {
                scenario.onActivity { it.startActivity(request) }
                assertTrue("Valid actions execute directly without a consent prompt or result screen",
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
            }
            assertEquals("One toast per explicit freeze; unfreeze stays silent: $messages",
                if (frozenCount != null || failed) 1 else 0, messages.size)
            val expectedCount = if (failed) 0 else frozenCount
            if (expectedCount != null) {
                assertEquals("Only the newly frozen installed app count is displayed",
                    expectedToast(expectedCount), messages)
            }
        } finally {
            instrumentation.runOnMainSync {
                lifecycle.removeLifecycleCallback(observer)
                launched.get()?.takeUnless { it.isDestroyed || it.isFinishing }?.finish()
            }
        }
    }

    private fun expectedToast(count: Int): List<List<String>> = listOf(buildList {
        add(context.resources.getQuantityString(R.plurals.apps_frozen_count, count, count))
        // Android 12+ includes the system-rendered app icon label separately.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            add(context.packageManager.getApplicationLabel(context.applicationInfo).toString())
    })

    @Test fun partialResultShowsOnlySevenNewlyFrozenApps() {
        val result = FreezeResult(
            changed = (1..7).map { "fixture.new.$it" }.toSet() + setOf("repair", "retained"),
            unchanged = setOf("already"),
            missing = setOf("missing"),
            failed = setOf("denied"),
            notInstalled = setOf("absent"),
            retainedSettings = setOf("retained"),
            previouslyFrozen = setOf("repair", "already"),
            firewallFailures = mapOf("fixture.new.1" to "unverified")
        )
        val messages = captureResultToastTextElements(instrumentation, context.packageName) {
            instrumentation.runOnMainSync { FreezeFeedback.show(result) }
        }
        assertEquals(expectedToast(7), messages)
    }

    @Test fun missingSingleFreezeShowsOneTruthfulToast() = withMissingTargets {
        assertActionFeedback(it, HailApi.ACTION_FREEZE, frozenCount = 0)
    }

    @Test fun missingBatchFreezeShowsOneTruthfulToast() = withMissingTargets {
        assertActionFeedback(it, HailApi.ACTION_FREEZE_ALL, frozenCount = 0)
    }

    @Test fun externalFreezeAndDeepLinkExecuteDirectlyAndShowOneTruthfulToast() = withMissingTargets {
        assertActionFeedback(it, HailApi.ACTION_FREEZE, frozenCount = 0, external = true)
        assertActionFeedback(it, HailApi.ACTION_FREEZE, frozenCount = 0,
            external = true, deepLink = true)
    }

    @Test fun missingSingleAndBatchUnfreezeFinishWithoutResultFeedback() = withMissingTargets {
        assertActionFeedback(it, HailApi.ACTION_UNFREEZE)
        assertActionFeedback(it, HailApi.ACTION_UNFREEZE_ALL, external = true)
        assertActionFeedback(it, HailApi.ACTION_UNFREEZE, external = true, deepLink = true)
    }

    @Test fun shortcutBulkUnfreezeFinishesWithoutResultFeedback() = withMissingTargets {
        assertActionFeedback(it, HailApi.ACTION_UNFREEZE_ALL, origin = HailApi.SHORTCUT)
    }

    @Test fun refusedFreezeShowsZeroCountAndUnfreezeStaysSilent() = withMissingTargets {
        assertActionFeedback(it, HailApi.ACTION_FREEZE, requestedPackage = context.packageName, failed = true)
        assertActionFeedback(it, HailApi.ACTION_UNFREEZE, requestedPackage = context.packageName)
    }

    @Test fun shortcutAndNotificationFreezeShowOneTruthfulToast() = withMissingTargets {
        assertActionFeedback(it, HailApi.ACTION_FREEZE_ALL, frozenCount = 0, origin = HailApi.SHORTCUT)
        assertActionFeedback(it, HailApi.ACTION_FREEZE_NON_WHITELISTED, frozenCount = 0,
            origin = HailApi.NOTIFICATION)
    }

    @Test fun autoFreezeExecutesWithoutConfirmationAndShowsOneCompletionToast() = withMissingTargets {
        assertActionFeedback(it, HailApi.ACTION_FREEZE_AUTO, frozenCount = 0, external = true)
        assertActionFeedback(it, HailApi.ACTION_FREEZE_AUTO, frozenCount = 0, external = true, deepLink = true)
    }
}
