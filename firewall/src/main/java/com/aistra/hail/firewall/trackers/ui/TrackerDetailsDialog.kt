package com.aistra.hail.firewall.trackers.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import androidx.lifecycle.LifecycleOwner
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.trackers.Tracker
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerRegistry
import com.aistra.hail.firewall.trackers.TrackerRepository
import com.aistra.hail.firewall.trackers.TrackerScanner.ScanResult
import com.aistra.hail.firewall.trackers.categoriesOf
import com.aistra.hail.firewall.ui.FirewallDialogBuilder
import com.aistra.hail.firewall.utils.AppKey
import com.google.android.material.checkbox.MaterialCheckBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Shared read-only scan details. Mutating controls are delegated to the host's existing flows. */
object TrackerDetailsDialog {
    fun show(
        context: Context,
        packageName: String,
        userId: Int,
        title: String,
        onFreeze: (() -> Unit)? = null,
        onFirewall: (() -> Unit)? = null,
        owner: LifecycleOwner? = context as? LifecycleOwner,
        extraInfo: String? = null,
        onOpenSettings: (() -> Unit)? = null,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var explicitScanPending = false
        val column = trackerColumn(context)
        column.addView(trackerText(context, packageName).apply { setTextIsSelectable(true) })
        extraInfo?.takeIf { it.isNotBlank() }?.let { column.addView(trackerText(context, it)) }
        val summary = trackerText(context, context.getString(R.string.hail_tracker_scanning), heading = true)
        column.addView(summary)
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_caution)))
        val details = trackerColumn(context, padding = false)
        column.addView(details)
        val inspect = trackerButton(context, context.getString(R.string.hail_tracker_inspect)) {}
        inspect.isEnabled = false
        column.addView(inspect)
        val rescan = trackerButton(context, context.getString(R.string.hail_tracker_rescan)) {}
        column.addView(rescan)
        val excluded = MaterialCheckBox(context).apply {
            text = context.getString(R.string.hail_tracker_excluded)
            isChecked = TrackerPreferences.isExcluded(context, packageName, userId)
            minHeight = context.trackerDp(48)
            setOnCheckedChangeListener { _, checked -> TrackerPreferences.setExcluded(context, packageName, userId, checked) }
        }
        column.addView(excluded)
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_excluded_help)))
        val dialog = FirewallDialogBuilder(context, owner).setTitle(title)
            .setView(trackerScroll(context, column))
            .setPositiveButton(R.string.hail_tracker_close, null).create()
        onFreeze?.let { callback ->
            column.addView(trackerButton(context, context.getString(R.string.hail_tracker_freeze_controls)) {
                dialog.dismiss(); callback()
            })
        }
        onFirewall?.let { callback ->
            column.addView(trackerButton(context, context.getString(R.string.hail_tracker_firewall_controls)) {
                dialog.dismiss(); callback()
            })
        }
        column.addView(trackerButton(context, context.getString(R.string.hail_tracker_open_settings)) {
            if (onOpenSettings != null) onOpenSettings()
            else if (userId == android.os.Process.myUid() / 100000) launchExternal(context) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }.apply { visibility = if (onOpenSettings != null || userId == android.os.Process.myUid() / 100000) View.VISIBLE else View.GONE })
        if (onOpenSettings != null && com.aistra.hail.firewall.firewall.AsusFirewallBackend.isAsus &&
            userId == android.os.Process.myUid() / 100000) {
            column.addView(trackerButton(context, context.getString(R.string.hail_hybrid_app)) {
                dialog.dismiss()
                com.aistra.hail.firewall.ui.HybridFirewallActivity.open(context, packageName)
            })
        }
        fun render(result: ScanResult?) {
            details.removeAllViews()
            summary.text = if (result == null) context.getString(if (explicitScanPending)
                R.string.hail_tracker_scanning else R.string.hail_tracker_not_scanned)
                else TrackerPresentation.summary(context, result)
            inspect.isEnabled = (result as? ScanResult.Success)?.inspection != null
            inspect.setOnClickListener {
                (result as? ScanResult.Success)?.inspection?.let { TrackerInspectionDialog.show(context, title, it, owner) }
            }
            when (result) {
                is ScanResult.Success -> {
                    val trackers = result.trackers.distinctBy { it.id }
                    val trackerCount = TrackerPresentation.trackerCount(result)
                    details.addView(trackerText(context, context.getString(R.string.hail_tracker_counts_details,
                        context.resources.getQuantityString(R.plurals.hail_tracker_count, trackerCount, trackerCount),
                        context.resources.getQuantityString(R.plurals.hail_tracker_sdk_count, trackers.size, trackers.size))))
                    details.addView(trackerText(context, context.getString(if (result.complete)
                        R.string.hail_tracker_complete_help else R.string.hail_tracker_partial_help)))
                    if (result.scannedAt > 0) details.addView(trackerText(context, context.getString(R.string.hail_tracker_scanned_at,
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(result.scannedAt)))))
                    details.addView(trackerText(context, context.getString(R.string.hail_tracker_version, result.versionCode, userId)))
                    if (result.databaseStamp.isNotBlank()) details.addView(trackerText(context,
                        context.getString(R.string.hail_tracker_database, result.databaseStamp)))
                    if (result.addedIds.isNotEmpty() || result.removedIds.isNotEmpty()) {
                        details.addView(trackerText(context, context.getString(R.string.hail_tracker_added_removed,
                            result.addedIds.size, result.removedIds.size), heading = true))
                        if (result.removedIds.isNotEmpty()) {
                            val catalog = TrackerRegistry.trackersIfLoaded().orEmpty().associateBy { it.id }
                            details.addView(trackerText(context, context.getString(R.string.hail_tracker_removed,
                                result.removedIds.joinToString(", ") { catalog[it]?.name ?: "#$it" })))
                        }
                    }
                    trackers.sortedBy { it.name.lowercase() }.forEach { tracker ->
                        val purposes = categoriesOf(tracker).joinToString(", ") { TrackerPresentation.categoryLabel(context, it) }
                        val name = buildString {
                            append(tracker.name)
                            if (purposes.isNotBlank()) append("\n").append(purposes)
                            if (tracker.id in result.addedIds) append("\n").append(context.getString(R.string.hail_tracker_new_sdk))
                        }
                        details.addView(trackerButton(context, name) {
                            showSdk(context, tracker, result.evidence[tracker.id].orEmpty(), owner)
                        })
                    }
                }
                is ScanResult.Failed -> details.addView(trackerText(context, context.getString(R.string.hail_tracker_unavailable_help)))
                null -> Unit
            }
        }
        fun requestScan(refresh: Boolean) {
            explicitScanPending = true
            rescan.isEnabled = false
            summary.setText(R.string.hail_tracker_scanning)
            scope.launch {
                val result = try {
                    TrackerRepository.scan(context, packageName, userId, priority = true, refresh = refresh)
                } finally {
                    explicitScanPending = false
                    rescan.isEnabled = true
                }
                // An exhausted supersession retry is a real unavailable result, not an endless spinner.
                render(result)
            }
        }
        rescan.setOnClickListener { requestScan(refresh = true) }
        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()
        scope.launch {
            TrackerRepository.results.map { it[AppKey.of(userId, packageName)] }.distinctUntilChanged().collect(::render)
        }
        // Opening details is an explicit read request even when automatic scanning is disabled.
        requestScan(refresh = false)
    }

    private fun launchExternal(context: Context, launch: () -> Unit) {
        try { launch() }
        catch (_: RuntimeException) {
            android.widget.Toast.makeText(context, com.aistra.hail.firewall.R.string.hail_fw_cannot_start,
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSdk(context: Context, tracker: Tracker, evidence: List<String>, owner: LifecycleOwner?) {
        val column = trackerColumn(context)
        val purposes = categoriesOf(tracker).joinToString(", ") { TrackerPresentation.categoryLabel(context, it) }
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_purpose, purposes)))
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_source, tracker.source)))
        column.addView(trackerText(context, if (evidence.isEmpty()) context.getString(R.string.hail_tracker_evidence_unavailable)
            else context.getString(R.string.hail_tracker_evidence, evidence.joinToString("\n"))).apply { setTextIsSelectable(true) })
        column.addView(trackerText(context, context.getString(R.string.hail_tracker_caution)))
        val website = Uri.parse(tracker.website)
        if (website.scheme in setOf("https", "http")) {
            column.addView(trackerButton(context, context.getString(R.string.hail_tracker_sdk_website)) {
                launchExternal(context) { context.startActivity(Intent(Intent.ACTION_VIEW, website).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            })
        }
        FirewallDialogBuilder(context, owner).setTitle(tracker.name)
            .setView(trackerScroll(context, column)).setPositiveButton(R.string.hail_tracker_close, null).show()
    }
}
