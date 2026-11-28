package com.aistra.hail.ui.apps

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import com.aistra.hail.app.AppRiskFilter

/** Keep the selected category and its dropdown visually consistent with Apps risk badges. */
class AppRiskFilterAdapter(context: Context) : ArrayAdapter<String>(
    context, android.R.layout.simple_spinner_item,
    AppRiskFilter.entries.map { AppRiskPresentation.filterLabel(context, it) }
) {
    init {
        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
        applyRiskColor(super.getView(position, convertView, parent), position)

    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
        applyRiskColor(super.getDropDownView(position, convertView, parent), position)

    private fun applyRiskColor(view: View, position: Int): View = view.apply {
        val label = this as TextView
        // Each layout retains its own theme colours when recycled from a coloured category.
        val neutral = label.tag as? ColorStateList ?: label.textColors.also { label.tag = it }
        label.setTextColor(AppRiskPresentation.colors(context, AppRiskFilter.entries[position].level, neutral))
    }
}
