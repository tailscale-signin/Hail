package com.aistra.hail.ui

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.aistra.hail.R
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.rog.power.BatterySaverRuntime
import com.aistra.hail.utils.HPackages
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Shared by Home and Apps. Menu labels describe the operation, never the device's current power mode. */
internal class BatterySaverActions(private val fragment: Fragment) {
    private val notificationPermission = fragment.registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val supported get() = BatterySaverRuntime.supported && HPackages.myUserId == 0

    data class Action(val pkg: String, val enable: Boolean) {
        val title get() = if (enable) R.string.rog_battery_add else R.string.rog_battery_remove
    }

    fun actionFor(info: ApplicationInfo): Action? {
        if (!supported) return null
        val managed = BatterySaverRuntime.state.value.apps.any { it.pkg == info.packageName && it.enabled }
        if (!managed) {
            val eligible = try { BatterySaverRuntime.eligible(fragment.requireContext(), info) }
            catch (_: RuntimeException) { false }
            if (!eligible) return null
        }
        return Action(info.packageName, !managed)
    }

    fun apply(action: Action) = save(listOf(action.pkg), action.enable)

    fun review(packages: Collection<String>, onAccepted: () -> Unit = {}) {
        if (!supported || packages.isEmpty()) return
        val marked = BatterySaverRuntime.state.value.apps.filter { it.enabled }.mapTo(hashSetOf()) { it.pkg }
        val selection = BatterySelectionReview(packages, marked)
        val origin = fragment.requireView()
        fun accept(enabled: Boolean) {
            if (fragment.view !== origin) return
            save(if (enabled) selection.toAdd else selection.toRemove, enabled, onAccepted)
        }
        val dialog = PrivateDialogBuilder(fragment.requireContext())
            .setTitle(R.string.rog_app_battery_menu)
            .setMessage(fragment.getString(
                if (selection.toAdd.isEmpty()) R.string.rog_battery_review_remove else R.string.rog_battery_review,
                selection.size, selection.toRemove.size))
            .setNegativeButton(android.R.string.cancel, null)
        if (selection.toAdd.isNotEmpty()) {
            dialog.setPositiveButton(R.string.rog_battery_add_selected) { _, _ -> accept(true) }
            if (selection.toRemove.isNotEmpty())
                dialog.setNeutralButton(R.string.rog_battery_remove_selected) { _, _ -> accept(false) }
        } else {
            dialog.setPositiveButton(R.string.rog_battery_remove_selected) { _, _ -> accept(false) }
        }
        dialog.show()
    }

    private fun save(packages: List<String>, enabled: Boolean, onSaved: () -> Unit = {}) {
        val root = fragment.view ?: return
        val context = root.context.applicationContext
        if (enabled && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: RuntimeException) {
                // An unavailable permission prompt must not crash the host or silently clear the selection.
                root.showActionFeedback(context.getString(R.string.rog_battery_notification_prompt_failed))
            }
        }
        // Navigating between Home and Apps must not interrupt a confirmed batch.
        fragment.requireActivity().lifecycleScope.launch {
            try {
                val result = BatterySaverRuntime.selectMany(context, packages, enabled)
                if (fragment.view !== root) return@launch
                if (result.skipped == 0 && result.changed + result.unchanged == packages.distinct().size) onSaved()
                val message = buildList {
                    if (result.changed > 0) {
                        val label = if (enabled) R.plurals.rog_battery_added else R.plurals.rog_battery_removed
                        add(context.resources.getQuantityString(label, result.changed, result.changed))
                    }
                    if (result.unchanged > 0) add(context.getString(R.string.rog_battery_unchanged, result.unchanged))
                    if (result.skipped > 0) add(context.getString(R.string.rog_battery_skipped, result.skipped))
                    if (result.changed > 0 && !RogPowerControls.available) add(context.getString(R.string.rog_battery_reconnect))
                }.joinToString(" ")
                Snackbar.make(root, message, Snackbar.LENGTH_LONG).setTextMaxLines(4).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (fragment.view === root) root.showActionFeedback(error.message ?: context.getString(R.string.rog_battery_failed))
            }
        }
    }
}
