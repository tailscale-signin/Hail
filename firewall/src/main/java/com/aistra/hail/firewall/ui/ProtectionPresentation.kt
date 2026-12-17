package com.aistra.hail.firewall.ui

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.utils.ProtectionNetworkScope
import com.aistra.hail.firewall.utils.ProtectionOwner
import com.aistra.hail.firewall.utils.ProtectionSnapshot
import com.aistra.hail.firewall.utils.ProtectionState
import com.aistra.hail.firewall.utils.ProtectionTarget
import com.google.android.material.color.MaterialColors

/** One badge vocabulary for Home, Apps, Firewall and their read-only details. */
object ProtectionPresentation {
    enum class Tone { BLOCKED, ATTENTION, NEUTRAL }

    fun tone(target: ProtectionTarget): Tone = if (target.pendingRelease) Tone.ATTENTION else when (target.state) {
        ProtectionState.VERIFIED_BLOCK -> Tone.BLOCKED
        ProtectionState.PENDING, ProtectionState.UNSUPPORTED, ProtectionState.UNVERIFIED -> Tone.ATTENTION
        ProtectionState.TEMPORARILY_ALLOWED, ProtectionState.NO_HAIL_RULE -> Tone.NEUTRAL
    }

    fun stateLabel(context: Context, target: ProtectionTarget): String = context.getString(when {
        target.pendingRelease -> R.string.hail_protection_release_pending
        target.pauseRestorePending -> R.string.hail_protection_pause_restoring
        target.manualPaused && !target.verified -> R.string.hail_protection_manual_paused
        else -> when (target.state) {
        ProtectionState.VERIFIED_BLOCK -> if (target.networkScope == ProtectionNetworkScope.METERED_NETWORKS)
            R.string.hail_protection_blocked_metered else R.string.hail_protection_blocked
        ProtectionState.TEMPORARILY_ALLOWED -> R.string.hail_protection_temporary
        ProtectionState.PENDING -> if (target.pendingRelease) R.string.hail_protection_release_pending else R.string.hail_protection_pending
        ProtectionState.UNSUPPORTED -> R.string.hail_protection_unsupported
        ProtectionState.UNVERIFIED -> R.string.hail_protection_unverified
        ProtectionState.NO_HAIL_RULE -> R.string.hail_protection_no_rule
    } })

    fun summary(context: Context, snapshot: ProtectionSnapshot): String {
        val unresolved = (snapshot.pendingKeys + snapshot.unsupportedKeys).size
        if (unresolved == 0 && snapshot.manualPendingChain) return context.getString(R.string.hail_protection_chain_pending)
        if (unresolved > 0 || snapshot.manualPendingChain) return context.getString(R.string.hail_protection_attention, unresolved)
        val blocked = snapshot.activeVerifiedKeys.size
        val automatic = snapshot.targets.values.count { it.verified &&
            (ProtectionOwner.AUTOMATIC in it.owners || ProtectionOwner.LOCKDOWN in it.owners) }
        return context.getString(when {
            snapshot.manualRequested -> R.string.hail_protection_manual_on
            automatic > 0 -> R.string.hail_protection_manual_off_automatic
            blocked > 0 -> R.string.hail_protection_manual_off_blocks
            else -> R.string.hail_protection_none
        }, if (!snapshot.manualRequested && automatic > 0) automatic else blocked)
    }

    fun color(view: View, target: ProtectionTarget): Int = when (tone(target)) {
        Tone.BLOCKED -> MaterialColors.getColor(view, androidx.appcompat.R.attr.colorError)
        Tone.ATTENTION -> ContextCompat.getColor(view.context, R.color.hail_tracker_badge_warning)
        Tone.NEUTRAL -> MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant)
    }

    fun bindSummary(view: TextView, snapshot: ProtectionSnapshot, onClick: () -> Unit) {
        view.text = summary(view.context, snapshot)
        view.contentDescription = view.context.getString(R.string.hail_protection_open_summary, view.text)
        view.isClickable = true
        view.isFocusable = true
        view.setOnClickListener { onClick() }
    }
}
