package com.aistra.hail.ui.home

import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.PreferenceManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.utils.HPackages
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class HomeActionBusyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val missing = "com.aistra.hail.testfixture.neverinstalled.homebusy"

    private fun withTargets(secondWhitelisted: Boolean = false, run: (ActivityScenario<MainActivity>) -> Unit) {
        val mode = preferences.getString(HailData.WORKING_MODE, null)
        val hadBiometric = preferences.contains(HailData.BIOMETRIC_LOGIN)
        val biometric = HailData.biometricLogin
        var saved = emptyList<AppInfo>()
        assertNull(HPackages.getApplicationInfoOrNull(missing))
        assertNull(HPackages.getApplicationInfoOrNull("$missing.second"))
        preferences.edit().putString(HailData.WORKING_MODE, HailData.MODE_SHIZUKU_DISABLE)
            .putBoolean(HailData.BIOMETRIC_LOGIN, false).commit()
        instrumentation.runOnMainSync {
            saved = HailData.checkedList.toList()
            val tag = HailData.tags.first().second
            HailData.checkedList.clear()
            HailData.checkedList.addAll(listOf(AppInfo(missing, tagIdList = mutableListOf(tag)),
                AppInfo("$missing.second", whitelisted = secondWhitelisted, tagIdList = mutableListOf(tag))))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "recycler_view")), 5_000))
                instrumentation.waitForIdleSync()
                run(scenario)
            }
        } finally {
            instrumentation.runOnMainSync {
                HailData.checkedList.clear()
                HailData.checkedList.addAll(saved)
            }
            preferences.edit().putString(HailData.WORKING_MODE, mode).apply {
                if (hadBiometric) putBoolean(HailData.BIOMETRIC_LOGIN, biometric)
                else remove(HailData.BIOMETRIC_LOGIN)
            }.commit()
            device.pressHome()
        }
    }

    private fun home(host: MainActivity) = (host.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
        as NavHostFragment).childFragmentManager.primaryNavigationFragment as HomeFragment

    private fun pager(host: MainActivity) = home(host).childFragmentManager.fragments
        .filterIsInstance<PagerFragment>().first { it.isResumed }

    @Test fun repeatedClickAndViewReplacementKeepOneActionUntilCompletion() = withTargets { scenario ->
        val finish = CompletableDeferred<Unit>()
        var originalView: View? = null
        val resumed = CountDownLatch(1)
        val observer = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentResumed(manager: FragmentManager, fragment: Fragment) {
                if (fragment is PagerFragment && fragment.view != null && fragment.view !== originalView)
                    resumed.countDown()
            }
        }
        try {
            scenario.onActivity { host ->
                val request = HomeActionGate.Request(setOf(missing, "$missing.second"), true,
                    HailData.workingMode, HPackages.myUserId)
                // Hold the same admission the real Home action uses, without mutating a package.
                assertNotNull(host.homeActions.launch(host.lifecycleScope, request) { finish.await() })
                host.fab.performClick() // The real handler must join even before busy-state collection.
                assertEquals(HomeActionGate.State(active = 1, completed = 0,
                    pendingPackages = setOf(missing, "$missing.second")), host.homeActions.state.value)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { host ->
                assertFalse(host.fab.isEnabled)
                assertTrue(pager(host).requireView().findViewById<SwipeRefreshLayout>(R.id.refresh).isRefreshing)
                originalView = pager(host).requireView()
                val fragment = home(host)
                fragment.childFragmentManager.registerFragmentLifecycleCallbacks(observer, false)
                fragment.parentFragmentManager.beginTransaction().detach(fragment).commitNow()
                fragment.parentFragmentManager.beginTransaction().attach(fragment)
                    .setPrimaryNavigationFragment(fragment).commitNow()
            }
            assertTrue("The replacement Home page must resume", resumed.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            scenario.onActivity { host ->
                assertNotSame(originalView, pager(host).requireView())
                assertFalse(host.fab.isEnabled)
                assertTrue(pager(host).requireView().findViewById<SwipeRefreshLayout>(R.id.refresh).isRefreshing)
                assertEquals(HomeActionGate.State(active = 1, completed = 0,
                    pendingPackages = setOf(missing, "$missing.second")), host.homeActions.state.value)
                finish.complete(Unit)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { host ->
                assertEquals(HomeActionGate.State(active = 0, completed = 1), host.homeActions.state.value)
                assertTrue(host.fab.isEnabled)
                assertTrue(host.fab.isClickable)
                assertTrue(host.fab.isLongClickable)
            }
        } finally {
            finish.complete(Unit)
            scenario.onActivity { home(it).childFragmentManager.unregisterFragmentLifecycleCallbacks(observer) }
        }
    }

    @Test fun busyCurrentActionPreservesDifferentLongPressTargets() = withTargets(secondWhitelisted = true) { scenario ->
        val finish = CompletableDeferred<Unit>()
        try {
            scenario.onActivity { host ->
                val request = HomeActionGate.Request(setOf(missing), true, HailData.workingMode, HPackages.myUserId)
                assertNotNull(host.homeActions.launch(host.lifecycleScope, request) { finish.await() })
                host.fab.performClick()
                assertEquals(1, host.homeActions.state.value.active)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { host ->
                assertFalse("Only the identical tap is disabled", host.fab.isClickable)
                assertTrue("Long press includes the whitelisted target and remains distinct", host.fab.isLongClickable)
                assertTrue(host.fab.isEnabled)
                assertTrue(pager(host).requireView().findViewById<SwipeRefreshLayout>(R.id.refresh).isRefreshing)
                assertEquals(HomeActionGate.State(active = 1, completed = 0,
                    pendingPackages = setOf(missing)), host.homeActions.state.value)
            }
        } finally { finish.complete(Unit) }
    }
}
