package com.aistra.hail.firewall.ui

import android.content.res.Configuration
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.aistra.hail.firewall.trackers.ui.TrackerPresentation
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.firewall.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProtectionTouchTargetTest {
    @Test fun ruleActionsHaveSeparate48dpTargetsAtLargeFontAndInBothDirections() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (scale in listOf(1f, 2f)) for (rtl in listOf(false, true)) for (night in listOf(false, true)) {
                val base = instrumentation.targetContext
                val config = Configuration(base.resources.configuration).apply {
                    fontScale = scale
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                }
                val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.HailFirewall_Theme_ShizuWall)
                val row = LayoutInflater.from(context).inflate(R.layout.hail_fw_item_app, null)
                row.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                val labels = row.findViewById<View>(R.id.hail_fw_trackerLabels).apply { visibility = View.VISIBLE }
                val density = context.resources.displayMetrics.density
                val minimum = (48 * density).toInt()
                row.measure(View.MeasureSpec.makeMeasureSpec((360 * density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                val actions = listOf(R.id.hail_fw_appInfoButton, R.id.hail_fw_appSwitch, R.id.hail_fw_appExpand)
                    .map { row.findViewById<View>(it) }
                (actions + labels).forEach {
                    assertTrue("width at font=$scale rtl=$rtl night=$night", it.measuredWidth >= minimum)
                    assertTrue("height at font=$scale rtl=$rtl night=$night", it.measuredHeight >= minimum)
                }
                val bounds = actions.map { view -> Rect().also(view::getHitRect) }
                for (i in bounds.indices) for (j in i + 1 until bounds.size)
                    assertFalse("neighbor touch bounds overlap", Rect.intersects(bounds[i], bounds[j]))
            }
        }
    }

    @Test fun recycledHiddenTrackerLabelLosesItsClickTargetAndOldDescription() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.HailFirewall_Theme_ShizuWall)
            val label = TextView(context).apply {
                text = "Earlier row"
                contentDescription = "Earlier row details"
                isFocusable = true
                setOnClickListener { error("Recycled click target") }
            }
            TrackerPresentation.bindDetected(label, context, null)
            assertEquals(View.GONE, label.visibility)
            assertTrue(label.text.isEmpty())
            assertNull(label.contentDescription)
            assertFalse(label.isFocusable)
            assertFalse(label.isClickable)
            assertFalse(label.performClick())
        }
    }

    @Test fun selectionCounterUsesItsWholeFrameAsASingleTouchTarget() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.HailFirewall_Theme_ShizuWall)
            val root = LayoutInflater.from(context).inflate(R.layout.hail_fw_activity_main, null)
            val frame = root.findViewById<View>(R.id.hail_fw_selectedCountContainer)
            val minimum = (48 * context.resources.displayMetrics.density).toInt()
            assertTrue(frame.layoutParams.width >= minimum && frame.layoutParams.height >= minimum)
            assertTrue(frame.isClickable && frame.isFocusable)
            assertFalse(root.findViewById<View>(R.id.hail_fw_selectedCountText).isClickable)
        }
    }
}
