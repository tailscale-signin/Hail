package com.aistra.hail.firewall.trackers.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.trackers.TrackerCategory
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerRepository
import com.aistra.hail.firewall.ui.FirewallDialogBuilder
import com.google.android.material.checkbox.MaterialCheckBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object TrackerDisplaySettings {
    fun show(context: Context, onChanged: (() -> Unit)? = null) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val column = trackerColumn(context)
        fun checkbox(title: Int, checked: Boolean) = MaterialCheckBox(context).apply {
            text = context.getString(title)
            isChecked = checked
            minHeight = context.trackerDp(48)
            column.addView(this)
        }
        val enabled = checkbox(R.string.hail_tracker_labels_enabled, TrackerPreferences.labelsEnabled(context))
        var visible = TrackerPreferences.visibleCategories(context)
        val visibilityButton = trackerButton(context, "") {}
        fun refreshVisibility() {
            visibilityButton.text = categorySummary(context, R.string.hail_tracker_visible_categories, visible)
        }
        visibilityButton.setOnClickListener {
            chooseCategories(context, R.string.hail_tracker_visible_categories, visible) { visible = it; refreshVisibility() }
        }
        refreshVisibility()
        column.addView(visibilityButton)
        val automatic = checkbox(R.string.hail_tracker_auto_scan, TrackerPreferences.automaticScanning(context))
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_offline_note)))
        column.addView(trackerButton(context, context.getString(R.string.hail_tracker_catalog_import)) {
            context.startActivity(Intent(context, TrackerCatalogImportActivity::class.java))
        })
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_catalog_trust)))
        column.addView(trackerButton(context, context.getString(R.string.hail_tracker_scan_apps)) {
            scope.launch {
                try {
                    val apps = withContext(Dispatchers.IO) {
                        context.packageManager.getInstalledApplications(0).map { it.packageName to android.os.Process.myUid() / 100000 }
                    }
                    TrackerRepository.requestAll(context, apps, force = true)
                    Toast.makeText(context, R.string.hail_tracker_scan_requested, Toast.LENGTH_SHORT).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.hail_tracker_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
        })
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_automatic_rules), heading = true))
        val autoFirewall = checkbox(R.string.hail_tracker_auto_firewall, TrackerPreferences.autoFirewallEnabled(context))
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_auto_firewall_help)))
        var ruleCategories = TrackerPreferences.autoFirewallCategories(context)
        val rulesButton = trackerButton(context, "") {}
        fun refreshRules() {
            rulesButton.text = categorySummary(context, R.string.hail_tracker_rule_categories, ruleCategories)
        }
        rulesButton.setOnClickListener {
            chooseCategories(context, R.string.hail_tracker_rule_categories, ruleCategories) { ruleCategories = it; refreshRules() }
        }
        refreshRules()
        column.addView(rulesButton)
        // Preserve saved choices while their prerequisites are off.
        fun syncControls() {
            visibilityButton.isEnabled = enabled.isChecked
            autoFirewall.isEnabled = automatic.isChecked
            rulesButton.isEnabled = automatic.isChecked && autoFirewall.isChecked
        }
        listOf(enabled, automatic, autoFirewall).forEach {
            it.setOnCheckedChangeListener { _, _ -> syncControls() }
        }
        syncControls()
        val dialog = FirewallDialogBuilder(context)
            .setTitle(R.string.hail_tracker_display_settings)
            .setView(trackerScroll(context, column))
            .setPositiveButton(R.string.hail_tracker_save) { _, _ ->
                TrackerPreferences.setLabelsEnabled(context, enabled.isChecked)
                TrackerPreferences.setVisibleCategories(context, visible)
                // Stop pending work first. On resume, publish the saved rule choices
                // before scheduling the first inventory.
                if (!automatic.isChecked) TrackerPreferences.setAutomaticScanning(context, false)
                TrackerPreferences.setAutoFirewallCategories(context, ruleCategories)
                TrackerPreferences.setAutoFirewallEnabled(context, autoFirewall.isChecked)
                if (automatic.isChecked) TrackerPreferences.setAutomaticScanning(context, true)
                onChanged?.invoke()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()
    }

    private fun categorySummary(context: Context, title: Int, categories: Set<TrackerCategory>): String =
        context.getString(title) + "\n" + categories.sortedBy { it.ordinal }
            .joinToString(", ") { TrackerPresentation.categoryLabel(context, it) }
            .ifEmpty { context.getString(R.string.hail_tracker_no_categories) }

    private fun chooseCategories(context: Context, title: Int, current: Set<TrackerCategory>, onSave: (Set<TrackerCategory>) -> Unit) {
        val categories = TrackerCategory.entries
        val selected = current.toMutableSet()
        FirewallDialogBuilder(context).setTitle(title)
            .setMultiChoiceItems(categories.map { TrackerPresentation.categoryLabel(context, it) }.toTypedArray(),
                categories.map { it in selected }.toBooleanArray()) { _, index, checked ->
                if (checked) selected.add(categories[index]) else selected.remove(categories[index])
            }
            .setPositiveButton(R.string.hail_tracker_save) { _, _ -> onSave(selected.toSet()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
