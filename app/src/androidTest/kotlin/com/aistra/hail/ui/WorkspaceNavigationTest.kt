package com.aistra.hail.ui

import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.R
import com.aistra.hail.ui.main.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private fun selector(name: String) = By.res(instrumentation.targetContext.packageName, name)
    private fun click(name: String) = requireNotNull(device.wait(Until.findObject(selector(name)), 10000)).click()

    // A tab can be selected while its destination is still entering. Wait for the
    // content and lifecycle, including when a saved fragment is being restored.
    private fun awaitBound(scenario: ActivityScenario<MainActivity>, tab: String): String {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var last: String? = null
        do {
            scenario.onActivity { last = it.previewObservation() }
            last?.let { status ->
                if (status.contains(" tab=$tab graph=7/7 ") &&
                    status.contains(" bound=true resumed=true ")) return status
            }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Timed out waiting for $tab. Last observation was $last")
    }

    @Test fun powerDumpIsSilentWithoutConsentAndOutsideSettings() {
        val token = "a".repeat(32)
        fun query(activity: MainActivity, value: String): String {
            val output = java.io.StringWriter()
            java.io.PrintWriter(output).use { printer ->
                activity.dump("", null, printer, arrayOf("hail-power-$value"))
            }
            return output.toString().trim()
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click("nav_settings")
            awaitBound(scenario, "settings")
            scenario.onActivity { activity ->
                assertTrue(requireNotNull(activity.previewObservation()).contains(" tab=settings "))
                assertEquals("", query(activity, token))
                activity.liveReading.allow(android.os.SystemClock.elapsedRealtime())
                assertEquals("", query(activity, token + "x"))
                if (requireNotNull(activity.previewObservation()).contains(" tabs=6/6 ") &&
                    !com.aistra.hail.utils.DiagnosticPrivacy.enabled(activity)) {
                    assertEquals("HAIL_POWER_WAIT $token", query(activity, token))
                }
            }
            click("nav_home")
            awaitBound(scenario, "home")
            scenario.onActivity { activity ->
                assertEquals("", query(activity, token))
                activity.liveReading.revoke()
            }
        }
    }

    @Test fun previewReportsTheBoundScreenWithoutCollectingItsContent() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for ((id, token) in listOf("nav_apps" to "apps", "nav_settings" to "settings", "nav_home" to "home")) {
                click(id)
                val observation = awaitBound(scenario, token)
                assertTrue(observation.startsWith("HAIL_PREVIEW_V1 id=com.aistra.hail.debug version="))
                assertFalse(observation.contains("packageName"))
            }
        }
    }

    @Test fun optionsSurviveRecreationAndHomeStaysAtTheRoot() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click("nav_apps")
            awaitBound(scenario, "apps")
            click("apps_options")
            assertTrue(device.wait(Until.hasObject(selector("apps_sort")), 5000))
            scenario.recreate()
            awaitBound(scenario, "apps")
            assertTrue(device.wait(Until.hasObject(selector("apps_sort")), 5000))
            click("apps_options")
            assertTrue(device.wait(Until.gone(selector("apps_sort")), 5000))
            click("nav_home")
            awaitBound(scenario, "home")
            scenario.onActivity {
                assertTrue(it.findViewById<View>(R.id.pager).isShown)
                val nav = (it.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment).navController
                assertEquals(R.id.nav_home, nav.currentDestination?.id)
                assertNull(nav.previousBackStackEntry)
            }
        }
    }

    @Test fun rapidDismissAndReplacePreservesTheNewestInlineMessage() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitBound(scenario, "home")
            scenario.onActivity {
                assertTrue(it.findViewById<View>(R.id.pager).isShown)
                val home = it.findViewById<View>(R.id.home_content)
                home.showActionFeedback("first")
                home.findViewById<View>(R.id.dismiss_action_feedback).performClick()
                home.showActionFeedback("latest")
            }
            device.waitForIdle()
            scenario.onActivity {
                val text = it.findViewById<TextView>(R.id.action_feedback_message)
                assertTrue(text.isShown)
                assertEquals("latest", text.text.toString())
            }
            click("dismiss_action_feedback")
            assertTrue(device.wait(Until.gone(selector("action_feedback_panel")), 5000))
        }
    }
}
