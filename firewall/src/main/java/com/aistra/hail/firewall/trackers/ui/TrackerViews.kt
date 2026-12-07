package com.aistra.hail.firewall.trackers.ui

import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.textview.MaterialTextView

internal fun Context.trackerDp(value: Int): Int = (resources.displayMetrics.density * value).toInt()

internal fun trackerColumn(context: Context, padding: Boolean = true) = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    if (padding) setPadding(context.trackerDp(24), context.trackerDp(8), context.trackerDp(24), context.trackerDp(16))
}

internal fun trackerScroll(context: Context, column: LinearLayout) = ScrollView(context).apply {
    isFillViewport = false
    addView(column)
}

internal fun trackerText(context: Context, value: CharSequence = "", heading: Boolean = false) = MaterialTextView(context).apply {
    text = value
    setTextAppearance(if (heading) com.google.android.material.R.style.TextAppearance_Material3_TitleSmall
        else com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
    setPadding(0, context.trackerDp(if (heading) 12 else 4), 0, context.trackerDp(4))
    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}

internal fun trackerButton(context: Context, title: CharSequence, onClick: () -> Unit) =
    MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = title
        isAllCaps = false
        minHeight = context.trackerDp(48)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setOnClickListener { onClick() }
    }
