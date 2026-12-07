package com.aistra.hail.ui.firewall

import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.adapters.AppListAdapter
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.model.AppInfo
import com.aistra.hail.firewall.trackers.Tracker
import com.aistra.hail.firewall.trackers.TrackerCategory
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerScanner.ScanResult
import com.google.android.material.button.MaterialButton
import com.aistra.hail.firewall.R as FirewallR
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Tests presentation only; adapters have no scan or firewall-operation callbacks. */
@RunWith(AndroidJUnit4::class)
class TrackerRowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tracker = Tracker(7, "Fixture analytics", listOf("Analytics", "Advertisement"), "", listOf("fixture.sdk"))

    @Test fun scanPayloadLeavesExpandedRuleControlsAndSelectionIntact() = withLabels {
        val themed = ContextThemeWrapper(context, FirewallR.style.HailFirewall_Theme_ShizuWall)
        val parent = FrameLayout(themed)
        val app = AppInfo("Example", "com.fixture.app", isSelected = true, uid = 10123,
            appFirewallMode = FirewallTargets.APP_MODE_SCREEN_LOCK)
        var opened: String? = null
        val adapter = AppListAdapter(onAppClick = {}, onAppLongClick = {}, onTrackerClick = { opened = it.key })
        adapter.setMode(FirewallMode.HYBRID)
        adapter.setExpanded(app.key, true)
        adapter.submitList(listOf(app))
        val holder = adapter.onCreateViewHolder(parent, 0)
        holder.bind(app)
        val ruleSummary = holder.itemView.findViewById<TextView>(FirewallR.id.hail_fw_packageName).text.toString()
        var changedPayload: Any? = null
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                changedPayload = payload
            }
        })
        adapter.setTrackerResults(mapOf(app.key to ScanResult.Success(listOf(tracker))))
        assertNotNull("A scan completion must use a payload", changedPayload)
        adapter.onBindViewHolder(holder, 0, mutableListOf(changedPayload!!))

        val labels = holder.itemView.findViewById<TextView>(FirewallR.id.hail_fw_trackerLabels)
        assertEquals(View.VISIBLE, labels.visibility)
        val compact = labels.text as Spanned
        assertEquals(listOf("1", "1", "1"), Regex("\\d+").findAll(compact).map { it.value }.toList())
        assertEquals(3, compact.getSpans(0, compact.length, ImageSpan::class.java).size)
        assertEquals(3, compact.getSpans(0, compact.length, ForegroundColorSpan::class.java)
            .map { it.foregroundColor }.distinct().size)
        assertFalse(compact.any { it.isLetter() })
        assertTrue(labels.contentDescription.contains(context.getString(FirewallR.string.hail_tracker_analytics)))
        assertTrue(labels.contentDescription.contains(context.getString(FirewallR.string.hail_tracker_advertising)))
        assertTrue(labels.performClick())
        assertEquals(app.key, opened)
        assertEquals(ruleSummary, holder.itemView.findViewById<TextView>(FirewallR.id.hail_fw_packageName).text.toString())
        assertEquals(View.VISIBLE, holder.itemView.findViewById<View>(FirewallR.id.hail_fw_appExpandedControls).visibility)
        assertTrue(holder.itemView.findViewById<MaterialButton>(FirewallR.id.hail_fw_modeScreenOff).isSelected)
        assertFalse(holder.itemView.findViewById<MaterialButton>(FirewallR.id.hail_fw_modeAlways).isSelected)
        assertTrue(holder.itemView.findViewById<MaterialButton>(FirewallR.id.hail_fw_modeForegroundOnly).isEnabled)
        assertTrue(adapter.currentList.single().isSelected)

        TrackerPreferences.setLabelsEnabled(context, false)
        holder.bindTrackers(app)
        assertEquals(View.GONE, labels.visibility)
        assertEquals(View.VISIBLE, holder.itemView.findViewById<View>(FirewallR.id.hail_fw_appModeControls).visibility)
    }

    @Test fun recycledRowsUseProfileKeysAndDoNotClaimIncompleteScansAreClean() = withLabels {
        val themed = ContextThemeWrapper(context, FirewallR.style.HailFirewall_Theme_ShizuWall)
        val main = AppInfo("Example", "com.fixture.app", uid = 10123)
        val profile = main.copy(userId = 10, uid = 1010123, hasInternet = false)
        var opened: String? = null
        val adapter = AppListAdapter(onAppClick = {}, onAppLongClick = {}, onTrackerClick = { opened = it.key })
        adapter.setTrackerResults(mapOf(main.key to ScanResult.Success(listOf(tracker)),
            profile.key to ScanResult.Success(emptyList(), complete = false)))
        val holder = adapter.onCreateViewHolder(FrameLayout(themed), 0)
        val labels = holder.itemView.findViewById<TextView>(FirewallR.id.hail_fw_trackerLabels)
        holder.bind(main)
        assertTrue(labels.contentDescription.contains(context.getString(FirewallR.string.hail_tracker_analytics)))
        holder.bind(profile)
        assertTrue(labels.text.contains("—"))
        assertFalse(labels.text.any { it.isDigit() || it.isLetter() })
        assertTrue(labels.contentDescription.contains(context.getString(FirewallR.string.hail_tracker_partial_empty)))
        assertTrue("Read-only details remain available when firewall controls are unavailable", labels.performClick())
        assertEquals(profile.key, opened)
        assertFalse(holder.itemView.findViewById<View>(FirewallR.id.hail_fw_appSwitch).isEnabled)
    }

    private fun withLabels(block: () -> Unit) {
        val previousEnabled = TrackerPreferences.labelsEnabled(context)
        val previousCategories = TrackerPreferences.visibleCategories(context)
        instrumentation.runOnMainSync {
            try {
                TrackerPreferences.setLabelsEnabled(context, true)
                TrackerPreferences.setVisibleCategories(context, TrackerCategory.entries.toSet())
                block()
            } finally {
                TrackerPreferences.setLabelsEnabled(context, previousEnabled)
                TrackerPreferences.setVisibleCategories(context, previousCategories)
            }
        }
    }
}
