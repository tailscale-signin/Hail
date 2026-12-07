package com.aistra.hail.firewall.trackers.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatSpinner
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.trackers.PackageInspection
import com.aistra.hail.firewall.ui.FirewallDialogBuilder
import com.google.android.material.textview.MaterialTextView

internal object TrackerInspectionDialog {
    private data class Row(val name: String, val detail: String, val type: String, val exported: Boolean = false, val boot: Boolean = false)

    fun show(context: Context, title: String, inspection: PackageInspection, owner: LifecycleOwner?) {
        val rows = inspection.components.map { component ->
            val detail = buildList {
                add(component.type)
                add(context.getString(if (component.exported) R.string.hail_tracker_exported else R.string.hail_tracker_not_exported))
                add(context.getString(if (component.enabled) R.string.hail_tracker_enabled else R.string.hail_tracker_disabled))
                if (component.bootReceiver) add(context.getString(R.string.hail_tracker_boot_receiver))
                if (component.type == "service") add(context.getString(R.string.hail_tracker_service_note))
                component.permission?.takeIf { it.isNotBlank() }?.let {
                    add(context.getString(R.string.hail_tracker_required_permission, it))
                }
            }.joinToString(" · ")
            Row(component.name, detail, component.type, component.exported, component.bootReceiver)
        } + inspection.permissions.map { permission ->
            Row(permission.name, context.getString(when (permission.granted) {
                true -> R.string.hail_tracker_permission_granted
                false -> R.string.hail_tracker_permission_denied
                null -> R.string.hail_tracker_permission_unknown
            }), "permission")
        }
        val column = trackerColumn(context)
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_inspection_note)))
        if (!inspection.complete) column.addView(trackerText(context, context.getString(R.string.hail_tracker_inspection_partial)))
        inspection.uid?.let { column.addView(trackerText(context, context.getString(R.string.hail_tracker_uid, it))) }
        inspection.sharedUserId?.let { column.addView(trackerText(context, context.getString(R.string.hail_tracker_shared_uid, it))) }
        val search = AppCompatEditText(context).apply {
            hint = context.getString(R.string.hail_tracker_inspection_search)
            setSingleLine()
            minHeight = context.trackerDp(48)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        column.addView(search)
        val filter = AppCompatSpinner(context).apply { minimumHeight = context.trackerDp(48) }
        val filterLabels = listOf(R.string.hail_tracker_component_all, R.string.hail_tracker_component_activities,
            R.string.hail_tracker_component_services, R.string.hail_tracker_component_receivers,
            R.string.hail_tracker_component_providers, R.string.hail_tracker_component_exported,
            R.string.hail_tracker_component_boot, R.string.hail_tracker_permissions)
        filter.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, filterLabels.map(context::getString)).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        column.addView(filter)
        val adapter = InspectionAdapter()
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            this.adapter = adapter
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                (context.resources.displayMetrics.heightPixels * .42f).toInt())
        }
        column.addView(list)
        val empty = trackerText(context, context.getString(R.string.hail_tracker_no_matches))
        column.addView(empty)
        fun filterRows() {
            val query = search.text?.toString().orEmpty().trim()
            adapter.rows = rows.filter { row ->
                val matches = when (filter.selectedItemPosition) {
                    1 -> row.type == "activity"
                    2 -> row.type == "service"
                    3 -> row.type == "receiver"
                    4 -> row.type == "provider"
                    5 -> row.exported
                    6 -> row.boot
                    7 -> row.type == "permission"
                    else -> true
                }
                matches && (query.isEmpty() || row.name.contains(query, ignoreCase = true) || row.detail.contains(query, ignoreCase = true))
            }
            empty.visibility = if (adapter.rows.isEmpty()) View.VISIBLE else View.GONE
            list.scrollToPosition(0)
        }
        filter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = filterRows()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        search.doAfterTextChanged { filterRows() }
        filterRows()
        FirewallDialogBuilder(context, owner).setTitle(title + " · " + context.getString(R.string.hail_tracker_inspect))
            .setView(trackerScroll(context, column)).setPositiveButton(R.string.hail_tracker_close, null).show()
    }

    private class InspectionAdapter : RecyclerView.Adapter<InspectionAdapter.Holder>() {
        var rows: List<Row> = emptyList()
            set(value) { field = value; notifyDataSetChanged() }

        class Holder(val name: MaterialTextView, val detail: MaterialTextView, column: LinearLayout) : RecyclerView.ViewHolder(column)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val column = trackerColumn(parent.context, padding = false)
            val name = trackerText(parent.context, heading = true).apply { setTextIsSelectable(true) }
            val detail = trackerText(parent.context).apply { setTextIsSelectable(true) }
            column.addView(name); column.addView(detail)
            return Holder(name, detail, column)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.name.text = rows[position].name
            holder.detail.text = rows[position].detail
        }
        override fun getItemCount(): Int = rows.size
    }
}
