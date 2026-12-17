package com.aistra.hail.firewall.ui

import android.content.res.Configuration
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.firewall.R
import org.junit.Assert.assertFalse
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
}
