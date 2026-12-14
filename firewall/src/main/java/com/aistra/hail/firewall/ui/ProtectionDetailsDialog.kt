package com.aistra.hail.firewall.ui

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.trackers.ui.trackerButton
import com.aistra.hail.firewall.trackers.ui.trackerColumn
import com.aistra.hail.firewall.trackers.ui.trackerScroll
import com.aistra.hail.firewall.trackers.ui.trackerText
import com.aistra.hail.firewall.utils.ProtectionExclusion
import com.aistra.hail.firewall.utils.ProtectionOwner
import com.aistra.hail.firewall.utils.ProtectionSnapshots
import com.aistra.hail.firewall.utils.ProtectionState
import com.aistra.hail.firewall.utils.ProtectionTarget
import com.aistra.hail.firewall.utils.TimedFirewallPauses
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** Opening details reads saved evidence and package identity; it never reconciles firewall rules. */
object ProtectionDetailsDialog {
    fun showSummary(context: Context, owner: LifecycleOwner) {
        owner.lifecycleScope.launch {
            val snapshot = ProtectionSnapshots.capture(context)
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
            val unresolved = (snapshot.pendingKeys + snapshot.unsupportedKeys).sorted()
            val builder = FirewallDialogBuilder(context, owner).setTitle(R.string.hail_protection_title)
                .setMessage(ProtectionPresentation.summary(context, snapshot) + "\n\n" +
                    context.getString(R.string.hail_protection_evidence))
                .setPositiveButton(android.R.string.ok, null)
            if (unresolved.isNotEmpty()) builder.setNeutralButton(R.string.hail_protection_review) { _, _ ->
                FirewallDialogBuilder(context, owner).setTitle(R.string.hail_protection_review)
                    .setItems(unresolved.map { "$it\n${ProtectionPresentation.stateLabel(context, snapshot.target(it))}" }.toTypedArray()) { _, which ->
                        show(context, owner, unresolved[which])
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
            builder.show()
        }
    }

    fun show(context: Context, owner: LifecycleOwner, key: String, title: String = key, onAppInfo: (() -> Unit)? = null) {
        owner.lifecycleScope.launch {
            val details = ProtectionSnapshots.details(context, key)
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
            var currentDialog: androidx.appcompat.app.AlertDialog? = null
            val column = trackerColumn(context)
            column.addView(trackerText(context, description(context, details), heading = false))
            val lease = TimedFirewallPauses.leases(context)[key]
            if (lease != null) {
                val remaining = lease.remainingMs
                column.addView(trackerText(context, if (lease.identityChanged)
                    context.getString(R.string.hail_protection_pause_identity_changed)
                    else if (lease.policyChanged) context.getString(R.string.hail_protection_pause_policy_changed)
                    else if (remaining > 0)
                    context.getString(R.string.hail_protection_pause_remaining, ceil(remaining / 60_000.0).toInt())
                    else context.getString(R.string.hail_protection_pause_restoring)))
            }
            val mode = FirewallMode.fromName(context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                .getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
            val canPause = ProtectionOwner.MANUAL in details.target.owners && details.target.verified &&
                !details.target.pendingRelease && details.snapshot.manualRequested &&
                AppKey.userIdOf(key) == android.os.Process.myUid() / 100_000 &&
                mode !in setOf(FirewallMode.WHITELIST, FirewallMode.FOCUS_TRACKER)
            if (lease == null && canPause || lease != null && !lease.identityChanged && !lease.policyChanged) {
                column.addView(trackerText(context, context.getString(R.string.hail_protection_pause_help)))
                column.addView(trackerButton(context, context.getString(if (lease != null)
                    R.string.hail_protection_resume else R.string.hail_protection_pause)) {
                    fun change(duration: Long?) {
                        currentDialog?.dismiss()
                        owner.lifecycleScope.launch {
                            try {
                                val operation = if (duration == null) TimedFirewallPauses.resume(context, key)
                                    else TimedFirewallPauses.pause(context, key, duration)
                                val receipt = operation.await()
                                if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                                if (!receipt.success || receipt.errors.isNotEmpty()) {
                                    FirewallDialogBuilder(context, owner).setMessage(R.string.hail_protection_change_failed)
                                        .setPositiveButton(android.R.string.ok, null).show()
                                } else show(context, owner, key, title, onAppInfo)
                            } catch (cancelled: CancellationException) { throw cancelled
                            } catch (_: Exception) {
                                if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
                                    FirewallDialogBuilder(context, owner).setMessage(R.string.hail_protection_change_failed)
                                        .setPositiveButton(android.R.string.ok, null).show()
                            }
                        }
                    }
                    if (lease != null) change(null) else {
                        FirewallDialogBuilder(context, owner).setTitle(R.string.hail_protection_pause)
                            .setItems(arrayOf(context.getString(R.string.hail_protection_pause_minute),
                                context.getString(R.string.hail_protection_pause_five), context.getString(R.string.hail_protection_pause_fifteen))) { _, index ->
                                change(longArrayOf(60_000, 300_000, 900_000)[index])
                            }.setNegativeButton(android.R.string.cancel, null).show()
                    }
                })
            }
            val builder = FirewallDialogBuilder(context, owner).setTitle(title)
                .setView(trackerScroll(context, column)).setPositiveButton(android.R.string.ok, null)
            if (onAppInfo != null) builder.setNeutralButton(R.string.hail_protection_app_info) { _, _ -> onAppInfo() }
            currentDialog = builder.show()
        }
    }

    fun description(context: Context, details: ProtectionSnapshots.Details): String = buildList {
        add(ProtectionPresentation.stateLabel(context, details.target))
        add(reason(context, details.target))
        val owners = ownerLabels(context, details.target)
        add(if (owners.isEmpty()) context.getString(R.string.hail_protection_no_owner)
            else context.getString(R.string.hail_protection_owners, owners.joinToString(", ")))
        details.uid?.let { add(context.getString(R.string.hail_protection_uid, it)) }
        if (details.siblings.isNotEmpty()) add(context.getString(R.string.hail_protection_shared,
            details.siblings.entries.sortedBy { it.key }.joinToString("\n") { (key, target) ->
                val remaining = ownerLabels(context, target).joinToString(", ")
                "$key: ${ProtectionPresentation.stateLabel(context, target)}" +
                    if (remaining.isBlank()) "" else " ($remaining)"
            }))
        if (details.target.state != ProtectionState.VERIFIED_BLOCK) add(context.getString(R.string.hail_protection_evidence))
    }.joinToString("\n\n")

    private fun ownerLabels(context: Context, target: ProtectionTarget): List<String> =
        target.owners.sortedBy { it.ordinal }.map { owner -> context.getString(when (owner) {
            ProtectionOwner.MANUAL -> R.string.hail_protection_owner_manual
            ProtectionOwner.AUTOMATIC -> R.string.hail_protection_owner_automatic
            ProtectionOwner.LOCKDOWN -> R.string.hail_protection_owner_lockdown
        }) }

    private fun reason(context: Context, target: ProtectionTarget): String = context.getString(when (target.exclusion) {
        ProtectionExclusion.PROTECTED_UID -> R.string.hail_protection_protected_uid
        ProtectionExclusion.CAPABILITY_UNAVAILABLE -> R.string.hail_protection_capability
        ProtectionExclusion.APP_NOT_INSTALLED -> R.string.hail_protection_absent
        ProtectionExclusion.IDENTITY_UNAVAILABLE -> R.string.hail_protection_identity
        ProtectionExclusion.RULE_CONFLICT -> R.string.hail_protection_conflict
        ProtectionExclusion.CLEANUP_PENDING -> R.string.hail_protection_cleanup
        else -> when (target.state) {
            ProtectionState.VERIFIED_BLOCK -> R.string.hail_protection_evidence
            ProtectionState.TEMPORARILY_ALLOWED -> R.string.hail_protection_temporary_help
            ProtectionState.NO_HAIL_RULE -> R.string.hail_protection_no_rule_help
            else -> R.string.hail_protection_wait
        }
    })
}
