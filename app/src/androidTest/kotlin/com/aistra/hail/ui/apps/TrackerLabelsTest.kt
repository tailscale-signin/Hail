package com.aistra.hail.ui.apps

import android.content.pm.ApplicationInfo
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.R
import com.aistra.hail.app.AppRisk
import com.aistra.hail.app.RiskLevel
import com.aistra.hail.firewall.trackers.Tracker
import com.aistra.hail.firewall.trackers.TrackerCategory
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerScanner.ScanResult
import com.aistra.hail.firewall.trackers.ui.TrackerPresentation
import com.aistra.hail.ui.main.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackerLabelsTest {
    @Test fun privacyPayloadAndCategoryVisibilityPreserveFreezeRiskAndRowSelection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val labels = TrackerPreferences.labelsEnabled(context)
        val automatic = TrackerPreferences.automaticScanning(context)
        val categories = TrackerPreferences.visibleCategories(context)
        TrackerPreferences.setAutomaticScanning(context, false)
        TrackerPreferences.setLabelsEnabled(context, true)
        TrackerPreferences.setVisibleCategories(context, TrackerCategory.entries.toSet())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { host ->
                    val adapter = AppsAdapter()
                    var tapped: String? = null
                    adapter.onTrackerClick = { tapped = it.info.packageName }
                    val holder = adapter.onCreateViewHolder(FrameLayout(host), 0)
                    val badge = holder.itemView.findViewById<TextView>(R.id.app_risk)
                    val name = holder.itemView.findViewById<TextView>(R.id.app_name)
                    val privacy = holder.itemView.findViewById<TextView>(R.id.app_privacy_labels)
                    val info = ApplicationInfo(host.applicationInfo).apply { packageName = "example.sdk.app" }
                    val initial = InstalledRow(info, "Example", frozen = false, installed = true, checked = false,
                        grayscale = false, sortTime = 0, risk = AppRisk(RiskLevel.UNSAFE, system = true))
                    holder.bindInfo(initial)
                    val riskText = badge.text.toString()
                    val riskColor = badge.currentTextColor
                    val nameColor = name.currentTextColor
                    val result = ScanResult.Success(listOf(Tracker(7, "Example SDK", listOf("analytics", "advertising"), "", listOf("example.sdk"))))
                    val updated = initial.copy(trackerResult = result)
                    val payload = AppsAdapter.DIFF.getChangePayload(initial, updated) as AppsAdapter.Changes
                    assertEquals(AppsAdapter.Changes(false, false, true), payload)
                    holder.bindChanges(updated, payload)
                    val compact = privacy.text as Spanned
                    assertEquals(listOf("1", "1", "1"), Regex("\\d+").findAll(compact).map { it.value }.toList())
                    assertEquals(3, compact.getSpans(0, compact.length, ImageSpan::class.java).size)
                    assertEquals(3, compact.getSpans(0, compact.length, ForegroundColorSpan::class.java)
                        .map { it.foregroundColor }.distinct().size)
                    assertFalse(compact.any { it.isLetter() })
                    assertTrue(privacy.contentDescription.contains("Analytics"))
                    assertTrue(privacy.contentDescription.contains("Advertising"))
                    assertTrue(privacy.contentDescription.contains("1 known SDK"))
                    privacy.performClick()
                    assertEquals(info.packageName, tapped)
                    assertEquals(riskText, badge.text.toString())
                    assertEquals(riskColor, badge.currentTextColor)
                    assertEquals(nameColor, name.currentTextColor)
                    TrackerPreferences.setVisibleCategories(host, setOf(TrackerCategory.ADVERTISING))
                    holder.bindChanges(updated, AppsAdapter.Changes(false, false, true))
                    val filtered = privacy.text as Spanned
                    assertEquals(listOf("1"), Regex("\\d+").findAll(filtered).map { it.value }.toList())
                    assertEquals(1, filtered.getSpans(0, filtered.length, ImageSpan::class.java).size)
                    assertFalse(privacy.contentDescription.contains("Analytics"))
                    assertTrue(privacy.contentDescription.contains("Advertising"))
                    assertEquals(riskText, badge.text.toString())
                    assertEquals(View.VISIBLE, privacy.visibility)
                    assertEquals(1, privacy.maxLines)
                    assertSame(holder.itemView.findViewById<View>(R.id.app_risk_tracker_row), privacy.parent)
                    assertSame(privacy.parent, (badge.parent as View).parent)
                    // A recycled detected row must not leak icons, click targets or blank space.
                    val library = Tracker(8, "Example library", listOf("push"), "", listOf("example.library"), isTracker = false)
                    for (empty in listOf(null, ScanResult.Failed, ScanResult.Success(emptyList()),
                        ScanResult.Success(emptyList(), complete = false), ScanResult.Success(listOf(library)))) {
                        holder.bindChanges(updated.copy(trackerResult = empty), AppsAdapter.Changes(false, false, true))
                        assertEquals(View.GONE, privacy.visibility)
                        assertEquals("", privacy.text.toString())
                        assertNull(privacy.contentDescription)
                        assertFalse(privacy.isClickable)
                    }
                    holder.bindChanges(updated, AppsAdapter.Changes(false, false, true))
                    assertEquals(View.VISIBLE, privacy.visibility)
                    TrackerPreferences.setVisibleCategories(host, setOf(TrackerCategory.LOCATION))
                    holder.bindChanges(updated, AppsAdapter.Changes(false, false, true))
                    assertEquals(View.GONE, privacy.visibility)
                    TrackerPreferences.setVisibleCategories(host, setOf(TrackerCategory.ADVERTISING))
                    holder.bindChanges(updated, AppsAdapter.Changes(false, false, true))
                    assertEquals(View.VISIBLE, privacy.visibility)
                    TrackerPreferences.setLabelsEnabled(host, false)
                    holder.bindChanges(updated, AppsAdapter.Changes(false, false, true))
                    assertEquals(View.GONE, privacy.visibility)
                    assertEquals(View.VISIBLE, badge.visibility)
                    adapter.onViewRecycled(holder)
                }
            }
        } finally {
            TrackerPreferences.setAutomaticScanning(context, automatic)
            TrackerPreferences.setVisibleCategories(context, categories)
            TrackerPreferences.setLabelsEnabled(context, labels)
        }
    }

    @Test fun incompleteAndUnreadableRowsNeverClaimNoKnownTrackers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clean = context.getString(com.aistra.hail.firewall.R.string.hail_tracker_no_known)
        assertEquals(clean, TrackerPresentation.summary(context, ScanResult.Success(emptyList(), complete = true)))
        assertNotEquals(clean, TrackerPresentation.summary(context, ScanResult.Success(emptyList(), complete = false)))
        assertNotEquals(clean, TrackerPresentation.summary(context, ScanResult.Failed))
        assertNotEquals(clean, TrackerPresentation.summary(context, null))
    }
}
