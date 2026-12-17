package com.aistra.hail.ui.apps

import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelStore
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.AppRisk
import com.aistra.hail.app.AppRiskFilter
import com.aistra.hail.app.BackupContent
import com.aistra.hail.app.HailData
import com.aistra.hail.app.RiskEvidence
import com.aistra.hail.app.RiskLevel
import com.aistra.hail.ui.home.HomeRow
import com.aistra.hail.ui.home.PagerAdapter
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.utils.AppRisks
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class AppRiskPresentationTest {
    @Test fun offlineCommunitySnapshotAndCoreFallbackAreAvailable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val risks = AppRisks.snapshot(context)
        fun info(pkg: String) = ApplicationInfo().apply {
            packageName = pkg
            flags = ApplicationInfo.FLAG_SYSTEM
            uid = 12345
        }
        val known = risks.classify(info("com.facebook.katana"))
        assertEquals(RiskLevel.RECOMMENDED, known.level)
        assertEquals(RiskEvidence.COMMUNITY_LIST, known.evidence)
        assertEquals(RiskLevel.RECOMMENDED, known.communityLevel)
        assertFalse(known.communityDescription.isNullOrBlank())
        assertEquals(RiskLevel.UNSAFE, risks.classify(info("com.android.systemui")).level)
        assertEquals(RiskLevel.UNKNOWN, risks.classify(info("com.oem.unknown.future.package")).level)
        val dependency = risks.classify(info("com.huawei.meetime"))
        assertEquals(listOf("com.huawei.hwvoipservice"), dependency.dependencies)
        val explanation = AppRiskPresentation.explanation(context, dependency)
        assertTrue(explanation.contains("com.huawei.hwvoipservice"))
        assertTrue(explanation.contains(AppRisks.SOURCE_COMMIT.take(12)))
        assertTrue(explanation.contains(context.getString(R.string.app_risk_evidence_limit)))
    }

    @Test fun appRowsColorRiskOnlyAndExpandGuidanceInline() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val adapter = AppsAdapter()
                val holder = adapter.onCreateViewHolder(FrameLayout(host), 0)
                val name = holder.itemView.findViewById<TextView>(R.id.app_name)
                val reason = holder.itemView.findViewById<TextView>(R.id.app_risk_reason)
                val badge = holder.itemView.findViewById<TextView>(R.id.app_risk)
                val originalColors = name.textColors
                val originalBadgeColors = badge.textColors
                fun row(pkg: String, risk: AppRisk) = InstalledRow(
                    ApplicationInfo(host.applicationInfo).apply { packageName = pkg }, pkg,
                    frozen = true, installed = true, checked = false, grayscale = true, sortTime = 0,
                    risk = risk
                )
                adapter.submitList(listOf(
                    row("test.critical", AppRisk(RiskLevel.UNSAFE, system = true,
                        communityDescription = "Keep this dependency.\nAnother feature needs it.")),
                    row("test.caution", AppRisk(RiskLevel.CAUTION, system = true)),
                    row("test.risky", AppRisk(RiskLevel.RISKY)),
                    row("test.recommended", AppRisk(RiskLevel.RECOMMENDED)),
                    row("test.system", AppRisk(RiskLevel.UNKNOWN, system = true)),
                    row("test.user", AppRisk())
                ))
                adapter.onBindViewHolder(holder, 0)
                assertSame(originalColors, name.textColors)
                assertEquals(host.getColor(R.color.app_risk_unsafe), badge.currentTextColor)
                assertFalse(name.isEnabled)
                assertTrue(badge.text.contains(host.getString(R.string.app_risk_unsafe)))
                assertEquals(View.GONE, reason.visibility)
                assertNotNull(badge.compoundDrawablesRelative[2])
                badge.performClick()
                assertEquals(View.VISIBLE, reason.visibility)
                assertEquals(Int.MAX_VALUE, reason.maxLines)
                for ((position, color) in listOf(1 to R.color.app_risk_caution,
                    2 to R.color.app_risk_risky, 3 to R.color.app_risk_recommended)) {
                    adapter.onBindViewHolder(holder, position)
                    assertSame(originalColors, name.textColors)
                    assertEquals(host.getColor(color), badge.currentTextColor)
                    assertEquals(View.GONE, reason.visibility)
                }
                adapter.onBindViewHolder(holder, 4)
                assertSame(originalColors, name.textColors)
                assertSame(originalBadgeColors, badge.textColors)
                assertEquals(View.GONE, reason.visibility)
                assertTrue(badge.text.contains(host.getString(R.string.app_risk_unknown)))
                adapter.onBindViewHolder(holder, 0)
                assertEquals(View.VISIBLE, reason.visibility)
                badge.performClick()
                assertEquals(View.GONE, reason.visibility)
                adapter.onBindViewHolder(holder, 5)
                assertSame(originalColors, name.textColors)
                assertSame(originalBadgeColors, badge.textColors)
                adapter.onViewRecycled(holder)

                // Recycled selector entries must also restore the neutral All/Unknown colours.
                val selector = AppRiskFilterAdapter(host)
                val parent = FrameLayout(host)
                val neutral = selector.getDropDownView(AppRiskFilter.ALL.ordinal, null, parent) as TextView
                val selectorColors = neutral.textColors
                val colored = selector.getDropDownView(AppRiskFilter.UNSAFE.ordinal, neutral, parent) as TextView
                assertEquals(host.getColor(R.color.app_risk_unsafe), colored.currentTextColor)
                val unknown = selector.getDropDownView(AppRiskFilter.UNKNOWN.ordinal, colored, parent) as TextView
                assertSame(selectorColors, unknown.textColors)
                assertEquals(host.getString(R.string.app_risk_unknown), unknown.text)
            }
        }
    }

    @Test fun riskCategoryFilterCombinesWithSearchAndState() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val keys = setOf(HailData.FILTER_RISK_LEVEL, HailData.FILTER_USER_APPS,
            HailData.FILTER_SYSTEM_APPS, HailData.FILTER_FROZEN_APPS, HailData.FILTER_UNFROZEN_APPS,
            HailData.WORKING_MODE, HailData.SORT_BY)
        val previous = preferences.all.filterKeys { it in keys }
        val store = ViewModelStore()
        lateinit var model: AppsViewModel
        fun rowsAfter(action: () -> Unit): List<InstalledRow> {
            val ready = CountDownLatch(1)
            val rows = AtomicReference<List<InstalledRow>>()
            var waiting = false
            val observer = Observer<List<InstalledRow>> {
                if (waiting) {
                    rows.set(it)
                    ready.countDown()
                }
            }
            instrumentation.runOnMainSync {
                model.displayApps.observeForever(observer)
                waiting = true
                action()
            }
            return try {
                assertTrue("App filtering completed", ready.await(20, TimeUnit.SECONDS))
                rows.get()
            } finally {
                instrumentation.runOnMainSync { model.displayApps.removeObserver(observer) }
            }
        }
        fun packages(rows: List<InstalledRow>) = rows.map { it.info.packageName }.toSet()
        preferences.edit().putString(HailData.WORKING_MODE, HailData.MODE_DEFAULT)
            .putString(HailData.SORT_BY, HailData.SORT_NAME)
            .putString(HailData.FILTER_RISK_LEVEL, AppRiskFilter.ALL.preferenceValue)
            .putBoolean(HailData.FILTER_USER_APPS, true).putBoolean(HailData.FILTER_SYSTEM_APPS, true)
            .putBoolean(HailData.FILTER_FROZEN_APPS, true).putBoolean(HailData.FILTER_UNFROZEN_APPS, true).commit()
        try {
            instrumentation.runOnMainSync {
                model = AppsViewModel(context.applicationContext as Application)
                store.put("risk-filter", model)
            }
            val all = rowsAfter { model.updateAppList() }
            assertTrue("The device has installed apps", all.isNotEmpty())
            for (filter in AppRiskFilter.entries) {
                val actual = rowsAfter {
                    HailData.changeAppsRiskFilter(filter)
                    model.updateDisplayAppList()
                }
                val expected = all.filter { filter.level == null || it.risk.level == filter.level }
                assertEquals("Exact category ${filter.name}", packages(expected), packages(actual))
                assertEquals(filter.preferenceValue, preferences.getString(HailData.FILTER_RISK_LEVEL, null))
                assertEquals(filter, HailData.appRiskFilter)
                assertEquals(filter.preferenceValue, BackupContent.portableSettings(preferences.all)[HailData.FILTER_RISK_LEVEL])
            }
            val unsafe = rowsAfter {
                HailData.changeAppsRiskFilter(AppRiskFilter.UNSAFE)
                model.updateDisplayAppList()
            }
            assertTrue("Core Android components have an Unsafe device rating", unsafe.isNotEmpty())
            assertTrue(rowsAfter { model.postQuery("hailrisktestnomatch7829493", 0L) }.isEmpty())
            assertEquals(AppRiskFilter.UNSAFE, HailData.appRiskFilter)
            assertEquals(packages(unsafe), packages(rowsAfter { model.postQuery("", 0L) }))
            val userOnly = rowsAfter {
                HailData.changeAppsFilter(HailData.FILTER_SYSTEM_APPS, false)
                model.updateDisplayAppList()
            }
            assertEquals(packages(unsafe.filterNot { it.risk.system }), packages(userOnly))
            val unfrozen = rowsAfter {
                HailData.changeAppsFilter(HailData.FILTER_SYSTEM_APPS, true)
                HailData.changeAppsFilter(HailData.FILTER_FROZEN_APPS, false)
                model.updateDisplayAppList()
            }
            assertEquals(packages(unsafe.filterNot { it.frozen }), packages(unfrozen))
            assertTrue(rowsAfter {
                HailData.changeAppsFilter(HailData.FILTER_UNFROZEN_APPS, false)
                model.updateDisplayAppList()
            }.isEmpty())
            val restored = rowsAfter {
                HailData.changeAppsFilter(HailData.FILTER_FROZEN_APPS, true)
                HailData.changeAppsFilter(HailData.FILTER_UNFROZEN_APPS, true)
                HailData.changeAppsRiskFilter(AppRiskFilter.ALL)
                model.updateDisplayAppList()
            }
            assertEquals(packages(all), packages(restored))
        } finally {
            instrumentation.runOnMainSync { store.clear() }
            preferences.edit().apply {
                keys.forEach { remove(it) }
                previous.forEach { (key, value) ->
                    when (value) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                    }
                }
            }.commit()
        }
    }

    @Test fun homeRowsKeepThemeColorsWhileSelectedAndHideInactiveLabel() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val adapter = PagerAdapter()
                val holder = adapter.onCreateViewHolder(FrameLayout(host), 0)
                val originalColors = holder.binding.appName.textColors
                fun row(pkg: String, risk: AppRisk, selected: Boolean = false) = HomeRow(
                    AppInfo(pkg), null, pkg, AppInfo.State.NOT_INSTALLED,
                    pinned = false, whitelisted = false, selected = selected, grayscale = true,
                    fontSize = 14f, risk = risk
                )
                adapter.submitList(listOf(
                    row("test.critical", AppRisk(RiskLevel.UNSAFE, system = true), selected = true),
                    row("test.system", AppRisk(system = true)),
                    row("test.user", AppRisk())
                ))
                adapter.onBindViewHolder(holder, 0)
                assertSame(originalColors, holder.binding.appName.textColors)
                assertTrue(holder.binding.appName.text.startsWith("✓ "))
                assertEquals(View.GONE, holder.binding.appAvailability.visibility)
                adapter.onBindViewHolder(holder, 1)
                assertSame(originalColors, holder.binding.appName.textColors)
                adapter.onBindViewHolder(holder, 2)
                assertSame(originalColors, holder.binding.appName.textColors)
                assertEquals(View.GONE, holder.binding.appAvailability.visibility)
                adapter.onViewRecycled(holder)
            }
        }
    }
}
