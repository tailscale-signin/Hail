package com.aistra.hail.firewall.adapters

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Animatable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.content.res.ColorStateList
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import com.aistra.hail.firewall.firewall.NetworkControls
import com.aistra.hail.firewall.firewall.NetworkScope
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.google.android.material.button.MaterialButtonToggleGroup
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import com.aistra.hail.firewall.model.AppInfo
import androidx.recyclerview.widget.RecyclerView
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.R
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.color.MaterialColors
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.utils.AppIds
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.utils.UiUtils
import com.aistra.hail.firewall.trackers.TrackerScanner
import com.aistra.hail.firewall.trackers.ui.TrackerPresentation
import com.aistra.hail.firewall.ui.ProtectionPresentation
import com.aistra.hail.firewall.ui.UiMotion
import com.aistra.hail.firewall.utils.ProtectionSnapshot
import com.aistra.hail.firewall.utils.ProtectionTarget

class AppInfoDiffCallback : DiffUtil.ItemCallback<AppInfo>() {
    override fun areItemsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean {
        return oldItem.key == newItem.key
    }

    override fun areContentsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean {
        return oldItem == newItem
    }
}

class AppListAdapter(
    private val onAppClick: (AppInfo) -> Unit,
    private val onAppLongClick: (AppInfo) -> Unit,
    private val onAppIconClick: (AppInfo) -> Unit = {},
    private val onAppSwitchLongClick: (AppInfo) -> Unit = {},
    private val onAppModeClick: (AppInfo, Int) -> Unit = { app, mode -> onAppClick(app.copy(appFirewallMode = mode)) },
    private val onNetworkClick: (AppInfo, NetworkScope, Boolean) -> Unit = { _, _, _ -> },
    private val onScopeClick: (AppInfo, Boolean) -> Unit = { _, _ -> },
    private val onExpansionChanged: (Set<String>) -> Unit = {},
    private val onTrackerClick: (AppInfo) -> Unit = {},
    private val onTrackerVisible: (AppInfo) -> Unit = {}
) : ListAdapter<AppInfo, AppListAdapter.AppViewHolder>(AppInfoDiffCallback()) {

    private val iconCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.byteCount / 1024
        }
    }

    private var selectionEnabled: Boolean = true
    private var policyEditingEnabled: Boolean = true
    private var currentMode: FirewallMode = FirewallMode.DEFAULT
    private val expanded = linkedSetOf<String>()
    private var trackerResults: Map<String, TrackerScanner.ScanResult> = emptyMap()
    private var protection: ProtectionSnapshot? = null

    fun setProtectionSnapshot(snapshot: ProtectionSnapshot) {
        val previous = protection
        if (previous?.revision == snapshot.revision) return
        protection = snapshot
        currentList.forEachIndexed { index, app ->
            if (previous?.target(app.key) != snapshot.target(app.key)) notifyItemChanged(index, PROTECTION_PAYLOAD)
        }
    }

    /** Scan completions change only the privacy line, leaving rule controls and icons alone. */
    fun setTrackerResults(results: Map<String, TrackerScanner.ScanResult>) {
        val previous = trackerResults
        trackerResults = results
        currentList.forEachIndexed { index, app ->
            if (previous[app.key] != results[app.key]) notifyItemChanged(index, TRACKER_PAYLOAD)
        }
    }

    fun refreshTrackerLabels() = notifyItemRangeChanged(0, itemCount, TRACKER_PAYLOAD)

    fun expandedKeys(): Set<String> = expanded.toSet()

    fun restoreExpandedKeys(keys: Collection<String>) {
        expanded.clear()
        expanded.addAll(keys)
        notifyItemRangeChanged(0, itemCount)
    }

    fun setExpanded(key: String, value: Boolean) {
        if (if (value) expanded.add(key) else expanded.remove(key)) {
            currentList.indexOfFirst { it.key == key }.takeIf { it >= 0 }?.let { notifyItemChanged(it) }
            onExpansionChanged(expanded.toSet())
        }
    }

    fun setPolicyEditingEnabled(enabled: Boolean) {
        if (policyEditingEnabled == enabled) return
        policyEditingEnabled = enabled
        notifyItemRangeChanged(0, itemCount)
    }

    fun refreshNetworkControls() = notifyItemRangeChanged(0, itemCount)


    fun setSelectionEnabled(enabled: Boolean) {
        if (selectionEnabled != enabled) {
            selectionEnabled = enabled
            notifyItemRangeChanged(0, itemCount)
        }
    }

    private var favoriteEnabled: Boolean = true

    fun setFavoriteEnabled(enabled: Boolean) {
        if (favoriteEnabled != enabled) {
            favoriteEnabled = enabled
            notifyItemRangeChanged(0, itemCount)
        }
    }

    private var infoButtonEnabled: Boolean = true

    fun setInfoButtonEnabled(enabled: Boolean) {
        if (infoButtonEnabled != enabled) {
            infoButtonEnabled = enabled
            notifyItemRangeChanged(0, itemCount)
        }
    }

    private var isWhitelistMode: Boolean = false

    fun setMode(mode: FirewallMode) {
        val whitelist = mode == FirewallMode.WHITELIST
        if (currentMode == mode) return
        currentMode = mode
        isWhitelistMode = whitelist
        notifyItemRangeChanged(0, itemCount)
    }

    private var mobileOnlyPackages: Set<String> = emptySet()

    private fun Set<String>.symmetricDifference(other: Set<String>): Set<String> = (this - other) + (other - this)

    fun setMobileOnlyPackages(packages: Set<String>) {
        if (mobileOnlyPackages == packages) return
        val changed = mobileOnlyPackages.symmetricDifference(packages)
        mobileOnlyPackages = packages
        currentList.forEachIndexed { index, app -> if (app.key in changed) notifyItemChanged(index) }
    }

    inner class AppViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val card: MaterialCardView = itemView as MaterialCardView
        val appIcon: ImageView = itemView.findViewById(R.id.hail_fw_appIcon)
        val appName: TextView = itemView.findViewById(R.id.hail_fw_appName)
        val packageName: TextView = itemView.findViewById(R.id.hail_fw_packageName)
        private val trackerLabels: TextView = itemView.findViewById(R.id.hail_fw_trackerLabels)
        val appSwitch: ImageView = itemView.findViewById(R.id.hail_fw_appSwitch)
        val profileBadge: TextView = itemView.findViewById(R.id.hail_fw_profileBadge)
        private val modeControls: View = itemView.findViewById(R.id.hail_fw_appModeControls)
        private val expandedControls: View = itemView.findViewById(R.id.hail_fw_appExpandedControls)
        private val expandButton: ImageView = itemView.findViewById(R.id.hail_fw_appExpand)
        private val globalPolicy: TextView = itemView.findViewById(R.id.hail_fw_appGlobalPolicy)
        private val modeExplanation: TextView = itemView.findViewById(R.id.hail_fw_appModeExplanation)
        private val networkControls: LinearLayout = itemView.findViewById(R.id.hail_fw_appNetworkControls)
        private val scopeControls: MaterialButtonToggleGroup = itemView.findViewById(R.id.hail_fw_appScopeControls)
        private val allScope: MaterialButton = itemView.findViewById(R.id.hail_fw_scopeAll)
        private val meteredScope: MaterialButton = itemView.findViewById(R.id.hail_fw_scopeMetered)
        private val screenOffButton: MaterialButton = itemView.findViewById(R.id.hail_fw_modeScreenOff)
        private val foregroundButton: MaterialButton = itemView.findViewById(R.id.hail_fw_modeForegroundOnly)
        private val alwaysButton: MaterialButton = itemView.findViewById(R.id.hail_fw_modeAlways)
        val appInfoButton: ImageView = itemView.findViewById(R.id.hail_fw_appInfoButton)
        val favoriteBadge: ImageView = itemView.findViewById(R.id.hail_fw_favoriteBadge)
        private var boundKey: String? = null
        private var boundFavorite: Boolean? = null
        private var boundSelected: Boolean? = null
        private var boundScope: Int? = null
        private var expandedKey: String? = null
        private var cardColorAnimator: ValueAnimator? = null

        fun bind(appInfo: AppInfo) {
            val pkg = appInfo.packageName

            UiUtils.loadAppIcon(appIcon, pkg, appInfo.userId, iconCache)

            appName.text = appInfo.appName
            packageName.text = ruleSummary(appInfo)
            TooltipCompat.setTooltipText(packageName, pkg)
            val modeIcon = when {
                isWhitelistMode -> if (appInfo.isSelected) R.drawable.hail_fw_check_24px else R.drawable.hail_fw_shield_24px
                currentMode == FirewallMode.FOCUS_TRACKER -> R.drawable.hail_fw_ic_picon_visibility
                effectiveMode(appInfo) == FirewallTargets.APP_MODE_SCREEN_LOCK -> R.drawable.hail_fw_mobile_lock_portrait_24px
                effectiveMode(appInfo) == FirewallTargets.APP_MODE_SMART_FOREGROUND -> R.drawable.hail_fw_touch_app_24px
                else -> R.drawable.hail_fw_shield_24px
            }
            packageName.setCompoundDrawablesRelativeWithIntrinsicBounds(modeIcon, 0, 0, 0)
            packageName.compoundDrawablePadding = (4 * itemView.resources.displayMetrics.density).toInt()
            androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(packageName,
                ColorStateList.valueOf(MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSurfaceVariant)))

            if (appInfo.userId != 0) {
                profileBadge.visibility = View.VISIBLE
                profileBadge.text = MultiUserApps.userLabel(itemView.context, appInfo.userId)
            } else {
                profileBadge.visibility = View.GONE
            }

            appInfoButton.visibility = if (infoButtonEnabled) View.VISIBLE else View.GONE
            appInfoButton.setOnClickListener { onAppIconClick(appInfo) }
            appInfoButton.contentDescription = itemView.context.getString(
                R.string.hail_fw_app_info_icon_content_description, appInfo.appName
            )
            appInfoButton.imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(
                    itemView, com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            )

            val scope = scopeOf(appInfo.key)
            val fromScope = boundScope.takeIf { boundKey == appInfo.key && it != scope }
            boundScope = scope
            if (fromScope != null) animateScope(fromScope, scope, appInfo.isSelected) else appSwitch.setImageResource(switchIcon(appInfo.key, appInfo.isSelected, false))
            if (isWhitelistMode && !appInfo.isSelectableIn(true)) appSwitch.setImageResource(R.drawable.hail_fw_circle_24dp)
            bindProtection(appInfo)

            val surfaceColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorSurface)
            val surfaceVariantColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorSurfaceVariant)
            val cardBgColor = if (appInfo.isSelected) {
                val primaryContainer = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorPrimaryContainer)
                ColorUtils.blendARGB(surfaceColor, primaryContainer, 0.55f)
            } else {
                ColorUtils.blendARGB(surfaceColor, surfaceVariantColor, 0.25f)
            }
            val animateSelection = UiMotion.enabled(itemView.context) && boundKey == appInfo.key && boundSelected != null &&
                boundSelected != appInfo.isSelected
            boundSelected = appInfo.isSelected
            cardColorAnimator?.cancel()
            if (animateSelection) {
                animateSelection(card.cardBackgroundColor.defaultColor, cardBgColor)
            } else {
                card.setCardBackgroundColor(cardBgColor)
            }

            val accent = if (appInfo.isSelected) {
                MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnPrimaryContainer)
            } else {
                MaterialColors.getColor(itemView, android.R.attr.colorPrimary)
            }
            favoriteBadge.imageTintList = android.content.res.ColorStateList.valueOf(accent)
            favoriteBadge.backgroundTintList = android.content.res.ColorStateList.valueOf(cardBgColor)
            val animateFavorite = UiMotion.enabled(itemView.context) && boundKey == appInfo.key && boundFavorite != null &&
                boundFavorite != appInfo.isFavorite
            boundKey = appInfo.key
            boundFavorite = appInfo.isFavorite
            if (animateFavorite) {
                animateFavoriteBadge(appInfo.isFavorite)
            } else {
                showFavoriteBadge(appInfo.isFavorite)
            }

            if (favoriteEnabled) {
                itemView.setOnLongClickListener {
                    onAppLongClick(appInfo)
                    true
                }
            } else {
                itemView.setOnLongClickListener(null)
            }

            val dim = if (appInfo.isSelectableIn(isWhitelistMode)) 1f else 0.5f
            (appInfoButton.parent as ViewGroup).children.forEach { it.alpha = if (it === appInfoButton) 1f else dim }
            bindInteractions(appInfo, selectionEnabled)
            bindModeControls(appInfo)
            bindExpandedControls(appInfo)
            bindTrackers(appInfo)
        }

        fun bindTrackers(appInfo: AppInfo) {
            TrackerPresentation.bind(trackerLabels, itemView.context, trackerResults[appInfo.key]) {
                onTrackerClick(appInfo)
            }
            onTrackerVisible(appInfo)
        }

        fun bindProtection(app: AppInfo) {
            val target = protection?.target(app.key) ?: ProtectionTarget(app.key)
            val state = if (protection == null) itemView.context.getString(R.string.hail_protection_loading)
                else ProtectionPresentation.stateLabel(itemView.context, target)
            packageName.text = "${ruleSummary(app)} · $state"
            appSwitch.imageTintList = ColorStateList.valueOf(ProtectionPresentation.color(itemView, target))
            itemView.contentDescription = "${app.appName}. ${packageName.text}"
            appSwitch.contentDescription = itemView.context.getString(R.string.hail_fw_app_rule_description,
                app.appName, packageName.text, app.packageName)
            appInfoButton.contentDescription = itemView.context.getString(R.string.hail_protection_row_details, app.appName, state)
        }

        private fun animateSelection(fromColor: Int, toColor: Int) {
            cardColorAnimator = ValueAnimator.ofArgb(fromColor, toColor).apply {
                duration = SELECTION_ANIM_MS
                addUpdateListener { card.setCardBackgroundColor(it.animatedValue as Int) }
                start()
            }
            appSwitch.setImageResource(switchIcon(boundKey.orEmpty(), boundSelected == true, true))
            (appSwitch.drawable as? Animatable)?.start()
        }

        private fun scopeOf(key: String) = if (key in mobileOnlyPackages) 1 else 0

        private fun slashIndex(selected: Boolean) = if (selected != isWhitelistMode) 0 else 1

        private fun switchIcon(key: String, selected: Boolean, animated: Boolean): Int =
            SWITCH_ICONS[scopeOf(key)][(if (animated) 2 else 0) + slashIndex(selected)]

        private fun animateScope(from: Int, to: Int, selected: Boolean) {
            if (!UiMotion.enabled(itemView.context)) {
                appSwitch.setImageResource(SWITCH_ICONS[to][slashIndex(selected)])
                return
            }
            val res = if (to != 0) SCOPE_IN[to] else SCOPE_OUT[from]
            appSwitch.setImageResource(res[slashIndex(selected)])
            (appSwitch.drawable as? Animatable)?.start()
        }

        /** Every mode remains configurable even while its saved selection is off. */
        private fun bindModeControls(appInfo: AppInfo) {
            modeControls.visibility = View.VISIBLE
            val largeText = itemView.resources.configuration.fontScale >= 1.5f
            (modeControls as LinearLayout).orientation = if (largeText) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            listOf(screenOffButton, foregroundButton, alwaysButton).forEach { button ->
                button.layoutParams = (button.layoutParams as LinearLayout.LayoutParams).apply {
                    width = if (largeText) ViewGroup.LayoutParams.MATCH_PARENT else 0
                    weight = if (largeText) 0f else 1f
                }
                button.maxLines = 3
                button.isSingleLine = false
                button.iconGravity = if (largeText) MaterialButton.ICON_GRAVITY_TEXT_START else MaterialButton.ICON_GRAVITY_TEXT_TOP
            }
            modeExplanation.setText(when (effectiveMode(appInfo)) {
                FirewallTargets.APP_MODE_SCREEN_LOCK -> R.string.hail_fw_rule_help_screen
                FirewallTargets.APP_MODE_SMART_FOREGROUND -> R.string.hail_fw_rule_help_foreground
                else -> R.string.hail_fw_rule_help_always
            })
            val canEdit = policyEditingEnabled && appInfo.isSelectable
            val primary = MaterialColors.getColor(itemView, android.R.attr.colorPrimary)
            val onPrimary = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnPrimary)
            val inactiveColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSurfaceVariant)

            fun bindRule(button: MaterialButton, mode: Int, description: Int, help: Int) {
                val active = appInfo.isSelectable && effectiveMode(appInfo) == mode
                val color = if (active) onPrimary else inactiveColor
                button.isSelected = active
                button.backgroundTintList = ColorStateList.valueOf(if (active) primary else Color.TRANSPARENT)
                button.iconTint = ColorStateList.valueOf(color)
                button.setTextColor(color)
                button.contentDescription = itemView.context.getString(description, appInfo.appName)
                TooltipCompat.setTooltipText(button, itemView.context.getString(help))
                button.setOnClickListener(if (canEdit) View.OnClickListener {
                    onAppModeClick(appInfo, mode)
                } else null)
                button.isEnabled = canEdit
                button.isClickable = canEdit
                button.alpha = if (canEdit) 1f else 0.45f
            }

            bindRule(screenOffButton, FirewallTargets.APP_MODE_SCREEN_LOCK, R.string.hail_fw_rule_screen_off_description, R.string.hail_fw_rule_help_screen)
            bindRule(foregroundButton, FirewallTargets.APP_MODE_SMART_FOREGROUND, R.string.hail_fw_rule_foreground_only_description, R.string.hail_fw_rule_help_foreground)
            bindRule(alwaysButton, FirewallTargets.APP_MODE_INHERIT, R.string.hail_fw_rule_always_description, R.string.hail_fw_rule_help_always)
        }

        private fun ruleSummary(app: AppInfo): String {
            val context = itemView.context
            if (isWhitelistMode) return context.getString(when {
                !app.isSelectableIn(true) -> R.string.hail_fw_rule_whitelist_excluded
                app.isSelected -> R.string.hail_fw_rule_whitelist_allow
                else -> R.string.hail_fw_rule_whitelist_block
            })
            val label = context.getString(if (currentMode == FirewallMode.FOCUS_TRACKER)
                R.string.hail_fw_rule_focus else modeLabel(effectiveMode(app)))
            return if (app.isSelected) label else context.getString(R.string.hail_fw_rule_disabled_summary, label)
        }

        private fun effectiveMode(app: AppInfo): Int = when (currentMode) {
            FirewallMode.SCREEN_LOCK_MODE -> FirewallTargets.APP_MODE_SCREEN_LOCK
            FirewallMode.SMART_FOREGROUND -> FirewallTargets.APP_MODE_SMART_FOREGROUND
            FirewallMode.DEFAULT, FirewallMode.ADAPTIVE -> FirewallTargets.APP_MODE_INHERIT
            else -> app.appFirewallMode
        }

        private fun modeLabel(mode: Int): Int = when (mode) {
            FirewallTargets.APP_MODE_SCREEN_LOCK -> R.string.hail_fw_rule_screen_off
            FirewallTargets.APP_MODE_SMART_FOREGROUND -> R.string.hail_fw_rule_foreground_only
            else -> R.string.hail_fw_rule_always
        }

        private fun bindExpandedControls(app: AppInfo) {
            val isExpanded = app.key in expanded
            val animate = expandedKey == app.key && isExpanded != (expandedControls.visibility == View.VISIBLE) &&
                itemView.isAttachedToWindow && UiMotion.enabled(itemView.context)
            expandedKey = app.key
            expandedControls.animate().cancel()
            expandButton.animate().cancel()
            expandedControls.visibility = if (isExpanded) View.VISIBLE else View.GONE
            expandedControls.alpha = 1f
            val rotation = if (isExpanded) 90f else 0f
            if (animate) {
                expandButton.animate().rotation(rotation).setDuration(160L)
                    .setInterpolator(DecelerateInterpolator()).start()
                if (isExpanded) {
                    expandedControls.alpha = 0.45f
                    expandedControls.animate().alpha(1f).setDuration(160L)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
            } else {
                expandButton.rotation = rotation
            }
            expandButton.contentDescription = itemView.context.getString(
                if (isExpanded) R.string.hail_fw_collapse_rules else R.string.hail_fw_expand_rules, app.appName)
            expandButton.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(itemView,
                com.google.android.material.R.attr.colorOnSurfaceVariant))
            expandButton.setOnClickListener {
                setExpanded(app.key, app.key !in expanded)
            }
            val overridden = currentMode == FirewallMode.WHITELIST || currentMode == FirewallMode.FOCUS_TRACKER
            globalPolicy.visibility = if (overridden) View.VISIBLE else View.GONE
            modeExplanation.visibility = if (overridden) View.GONE else View.VISIBLE
            if (overridden) {
                val label = if (currentMode == FirewallMode.WHITELIST) R.string.hail_fw_firewall_mode_whitelist else R.string.hail_fw_firewall_mode_focus_tracker
                val global = itemView.context.getString(R.string.hail_fw_rules_global_override, itemView.context.getString(label))
                val saved = itemView.context.getString(R.string.hail_fw_saved_rule_summary,
                    itemView.context.getString(modeLabel(app.appFirewallMode)))
                globalPolicy.text = "$global · $saved"
                TooltipCompat.setTooltipText(globalPolicy, itemView.context.getString(R.string.hail_fw_rules_global_help))
                bindProtection(app)
            }
            if (!isExpanded) return
            bindNetworkControls(app)
            scopeControls.clearOnButtonCheckedListeners()
            val mobileOnly = FirewallTargets.isMobileOnly(mobileOnlyPackages, app.key, MultiUserApps.isEnabled(itemView.context))
            scopeControls.check(if (mobileOnly) R.id.hail_fw_scopeMetered else R.id.hail_fw_scopeAll)
            val canEdit = policyEditingEnabled && app.isSelectable && PerUidFirewall.supportsMobileOnly(itemView.context)
            allScope.isEnabled = canEdit
            meteredScope.isEnabled = canEdit
            TooltipCompat.setTooltipText(allScope, itemView.context.getString(R.string.hail_fw_scope_all_help))
            TooltipCompat.setTooltipText(meteredScope, itemView.context.getString(R.string.hail_fw_scope_metered_help))
            scopeControls.addOnButtonCheckedListener { _, id, checked ->
                if (checked && canEdit && (id == R.id.hail_fw_scopeMetered) != mobileOnly) {
                    onScopeClick(app, id == R.id.hail_fw_scopeMetered)
                }
            }
        }

        private fun bindNetworkControls(app: AppInfo) {
            // A backend name is not evidence that an independent scope can be changed.
            val controls = NetworkControls.snapshot(itemView.context, app.key)
            if (controls.none { it.available }) {
                networkControls.visibility = View.GONE
                networkControls.removeAllViews()
                networkControls.contentDescription = null
                networkControls.isFocusable = false
                TooltipCompat.setTooltipText(networkControls, null)
                return
            }
            networkControls.visibility = View.VISIBLE
            if (networkControls.childCount != controls.size) {
                networkControls.removeAllViews()
                controls.forEach { _ ->
                    val button = MaterialButton(itemView.context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        minWidth = 0
                        minHeight = (72 * resources.displayMetrics.density).toInt()
                        setPadding(2, 4, 2, 4)
                        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelSmall)
                        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_TOP
                        iconPadding = (4 * resources.displayMetrics.density).toInt()
                        iconSize = (22 * resources.displayMetrics.density).toInt()
                        isAllCaps = false
                    }
                    networkControls.addView(button)
                }
            }
            TooltipCompat.setTooltipText(networkControls, controls.mapNotNull { it.reason }.distinct().joinToString("\n"))
            networkControls.contentDescription = controls.mapNotNull { it.reason }.distinct().joinToString(" ")
            networkControls.isFocusable = true
            controls.forEachIndexed { index, control ->
                val button = networkControls.getChildAt(index) as MaterialButton
                val label = when (control.scope) {
                    NetworkScope.WIFI -> R.string.hail_fw_network_wifi
                    NetworkScope.MOBILE -> R.string.hail_fw_network_mobile
                    NetworkScope.LOCAL -> R.string.hail_fw_network_local
                    NetworkScope.VPN -> R.string.hail_fw_network_vpn
                }
                val icon = when (control.scope) {
                    NetworkScope.WIFI -> R.drawable.hail_fw_ic_picon_wifi
                    NetworkScope.MOBILE -> R.drawable.hail_fw_ic_picon_signal_cellular_alt
                    NetworkScope.LOCAL -> R.drawable.hail_fw_ic_picon_lan
                    NetworkScope.VPN -> R.drawable.hail_fw_shield_24px
                }
                val state = when {
                    !control.available -> R.string.hail_fw_network_unavailable
                    control.blocked -> R.string.hail_fw_network_block
                    else -> R.string.hail_fw_network_allow
                }
                val color = when {
                    !control.available -> MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSurfaceVariant)
                    control.blocked -> MaterialColors.getColor(itemView, androidx.appcompat.R.attr.colorError)
                    else -> ContextCompat.getColor(itemView.context, R.color.hail_fw_network_allowed_color)
                }
                val title = itemView.context.getString(label)
                val stateText = itemView.context.getString(state)
                button.text = "$title\n$stateText"
                button.setIconResource(icon)
                button.iconTint = ColorStateList.valueOf(color)
                button.setTextColor(color)
                button.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                button.contentDescription = itemView.context.getString(R.string.hail_fw_network_rule_description,
                    title, stateText, control.reason.orEmpty())
                TooltipCompat.setTooltipText(button, control.reason ?: button.contentDescription)
                // A disabled choice cannot mutate policy. The row retains a help tooltip below.
                button.isEnabled = control.available && policyEditingEnabled && app.isSelectable
                button.alpha = if (control.available) 1f else 0.65f
                button.setOnClickListener(if (button.isEnabled) View.OnClickListener {
                    onNetworkClick(app, control.scope, !control.blocked)
                } else null)
            }
        }

        private fun showFavoriteBadge(favorite: Boolean) {
            favoriteBadge.animate().cancel()
            favoriteBadge.visibility = if (favorite) View.VISIBLE else View.GONE
            favoriteBadge.alpha = if (favorite) 1f else 0f
            favoriteBadge.scaleX = 1f
            favoriteBadge.scaleY = 1f
        }

        private fun animateFavoriteBadge(favorite: Boolean) {
            favoriteBadge.animate().cancel()
            if (favorite) {
                favoriteBadge.visibility = View.VISIBLE
                favoriteBadge.alpha = 0f
                favoriteBadge.scaleX = FAVORITE_SCALE_FROM
                favoriteBadge.scaleY = FAVORITE_SCALE_FROM
                favoriteBadge.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(FAVORITE_FADE_IN_MS)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                favoriteBadge.animate()
                    .alpha(0f)
                    .scaleX(FAVORITE_SCALE_FROM)
                    .scaleY(FAVORITE_SCALE_FROM)
                    .setDuration(FAVORITE_FADE_OUT_MS)
                    .setInterpolator(AccelerateInterpolator())
                    .withEndAction { favoriteBadge.visibility = View.GONE }
                    .start()
            }
        }

        private fun bindInteractions(appInfo: AppInfo, selectionEnabled: Boolean) {
            val blockable = appInfo.isSelectableIn(isWhitelistMode)
            if (selectionEnabled && blockable) {
                val toggled = appInfo.copy(isSelected = !appInfo.isSelected)
                appSwitch.isEnabled = true
                appSwitch.alpha = 1.0f
                itemView.isClickable = true
                itemView.setOnClickListener {
                    setExpanded(appInfo.key, appInfo.key !in expanded)
                }
                appSwitch.setOnClickListener {
                    if (toggled.isSelected) setExpanded(appInfo.key, true)
                    onAppClick(toggled)
                }
                appSwitch.setOnLongClickListener { onAppSwitchLongClick(appInfo); true }
                return
            }

            appSwitch.isEnabled = false
            appSwitch.setOnClickListener(null)
            appSwitch.setOnLongClickListener(null)
            appSwitch.alpha = 0.4f

            val explainUnsupported = selectionEnabled && !blockable
            itemView.isClickable = explainUnsupported
            if (explainUnsupported) {
                itemView.setOnClickListener {
                    val message = when {
                        isWhitelistMode && AppIds.isSystemUid(appInfo.uid) -> R.string.hail_fw_system_uid_whitelist_excluded
                        appInfo.hasInternet -> R.string.hail_fw_app_unsupported_system_uid
                        else -> R.string.hail_fw_app_info_internet_no
                    }
                    Snackbar.make(itemView, message, Snackbar.LENGTH_LONG)
                        .setTextMaxLines(4)
                        .setAction(R.string.hail_fw_ok) { }
                        .show()
                }
            } else {
                itemView.setOnClickListener {
                    setExpanded(appInfo.key, appInfo.key !in expanded)
                }
                itemView.isClickable = true
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.hail_fw_item_app, parent, false)
        return AppViewHolder(view)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == TRACKER_PAYLOAD || it == PROTECTION_PAYLOAD }) {
            if (TRACKER_PAYLOAD in payloads) holder.bindTrackers(getItem(position))
            if (PROTECTION_PAYLOAD in payloads) holder.bindProtection(getItem(position))
        } else {
            holder.bind(getItem(position))
        }
    }

    private companion object {
        const val TRACKER_PAYLOAD = "tracker_labels"
        const val PROTECTION_PAYLOAD = "protection_state"
        const val FAVORITE_FADE_IN_MS = 180L
        const val FAVORITE_FADE_OUT_MS = 160L
        const val FAVORITE_SCALE_FROM = 0.8f
        const val SELECTION_ANIM_MS = 220L
        val SWITCH_ICONS = listOf(
            intArrayOf(R.drawable.hail_fw_circle_block_24dp, R.drawable.hail_fw_circle_24dp, R.drawable.hail_fw_avd_slash_draw, R.drawable.hail_fw_avd_slash_erase),
            intArrayOf(R.drawable.hail_fw_mobile_circle_block_24dp, R.drawable.hail_fw_mobile_circle_24dp, R.drawable.hail_fw_avd_mobile_draw, R.drawable.hail_fw_avd_mobile_erase)
        )
        val SCOPE_IN = listOf(
            intArrayOf(),
            intArrayOf(R.drawable.hail_fw_avd_mobile_bars_in_block, R.drawable.hail_fw_avd_mobile_bars_in)
        )
        val SCOPE_OUT = listOf(
            intArrayOf(),
            intArrayOf(R.drawable.hail_fw_avd_mobile_bars_out_block, R.drawable.hail_fw_avd_mobile_bars_out)
        )
    }
}
