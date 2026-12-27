package com.aistra.hail.views

import android.content.Context
import android.util.AttributeSet
import android.widget.ScrollView

/** Compact for one line, scrollable for long reports and large accessibility fonts. */
class PanelScrollView(context: Context, attrs: AttributeSet) : ScrollView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = (minOf(208, resources.configuration.screenHeightDp / 3) * resources.displayMetrics.density).toInt()
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) cap
            else minOf(cap, MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST))
    }
}
