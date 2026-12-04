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
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import com.aistra.hail.firewall.model.AppInfo
import androidx.recyclerview.widget.RecyclerView
import com.aistra.hail.firewall.FirewallMode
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
    private val onAppSwitchLongClick: (AppInfo) -> Unit = {}
) : ListAdapter<AppInfo, AppListAdapter.AppViewHolder>(AppInfoDiffCallback()) {

    private val iconCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.byteCount / 1024
        }
    }

    private var selectionEnabled: Boolean = true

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

    private var isHybridMode: Boolean = false
    private var isWhitelistMode: Boolean = false

    fun setMode(mode: FirewallMode) {
        val hybrid = mode == FirewallMode.HYBRID
        val whitelist = mode == FirewallMode.WHITELIST
        if (isHybridMode == hybrid && isWhitelistMode == whitelist) return
        isHybridMode = hybrid
        isWhitelistMode = whitelist
        notifyItemRangeChanged(0, itemCount)
    }

    private var mobileOnlyPackages: Set<String> = emptySet()
    private var wifiOnlyPackages: Set<String> = emptySet()

    private fun Set<String>.symmetricDifference(other: Set<String>): Set<String> = (this - other) + (other - this)

    fun setMobileOnlyPackages(packages: Set<String>, wifi: Set<String>) {
        if (mobileOnlyPackages == packages && wifiOnlyPackages == wifi) return
        val changed = mobileOnlyPackages.symmetricDifference(packages) + wifiOnlyPackages.symmetricDifference(wifi)
        mobileOnlyPackages = packages
        wifiOnlyPackages = wifi
        currentList.forEachIndexed { index, app -> if (app.key in changed) notifyItemChanged(index) }
    }

    inner class AppViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val card: MaterialCardView = itemView as MaterialCardView
        val appIcon: ImageView = itemView.findViewById(R.id.hail_fw_appIcon)
        val appName: TextView = itemView.findViewById(R.id.hail_fw_appName)
        val packageName: TextView = itemView.findViewById(R.id.hail_fw_packageName)
        val appSwitch: ImageView = itemView.findViewById(R.id.hail_fw_appSwitch)
        val profileBadge: TextView = itemView.findViewById(R.id.hail_fw_profileBadge)
        private val modeControls: View = itemView.findViewById(R.id.hail_fw_appModeControls)
        private val screenOffButton: MaterialButton = itemView.findViewById(R.id.hail_fw_modeScreenOff)
        private val foregroundButton: MaterialButton = itemView.findViewById(R.id.hail_fw_modeForegroundOnly)
        private val alwaysButton: MaterialButton = itemView.findViewById(R.id.hail_fw_modeAlways)
        val appInfoButton: ImageView = itemView.findViewById(R.id.hail_fw_appInfoButton)
        val favoriteBadge: ImageView = itemView.findViewById(R.id.hail_fw_favoriteBadge)
        private var boundKey: String? = null
        private var boundFavorite: Boolean? = null
        private var boundSelected: Boolean? = null
        private var boundScope: Int? = null
        private var cardColorAnimator: ValueAnimator? = null

        fun bind(appInfo: AppInfo) {
            val pkg = appInfo.packageName

            UiUtils.loadAppIcon(appIcon, pkg, appInfo.userId, iconCache)

            appName.text = appInfo.appName
            packageName.text = pkg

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
            val tintColor = if (appInfo.isSelected) {
                MaterialColors.getColor(itemView, android.R.attr.colorPrimary)
            } else {
                MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSurfaceVariant)
            }
            appSwitch.imageTintList = android.content.res.ColorStateList.valueOf(tintColor)
            itemView.contentDescription = itemView.context.getString(
                if (appInfo.isSelected) R.string.hail_fw_app_switch_selected else R.string.hail_fw_app_switch_unselected,
                appInfo.appName, appInfo.packageName
            )

            val surfaceColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorSurface)
            val surfaceVariantColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorSurfaceVariant)
            val cardBgColor = if (appInfo.isSelected) {
                val primaryContainer = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorPrimaryContainer)
                ColorUtils.blendARGB(surfaceColor, primaryContainer, 0.55f)
            } else {
                ColorUtils.blendARGB(surfaceColor, surfaceVariantColor, 0.25f)
            }
            val animateSelection = boundKey == appInfo.key && boundSelected != null &&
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
            val animateFavorite = boundKey == appInfo.key && boundFavorite != null &&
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

        private fun scopeOf(key: String) = when (key) {
            in wifiOnlyPackages -> 2
            in mobileOnlyPackages -> 1
            else -> 0
        }

        private fun slashIndex(selected: Boolean) = if (selected != isWhitelistMode) 0 else 1

        private fun switchIcon(key: String, selected: Boolean, animated: Boolean): Int =
            SWITCH_ICONS[scopeOf(key)][(if (animated) 2 else 0) + slashIndex(selected)]

        private fun animateScope(from: Int, to: Int, selected: Boolean) {
            val res = if (to != 0) SCOPE_IN[to] else SCOPE_OUT[from]
            appSwitch.setImageResource(res[slashIndex(selected)])
            (appSwitch.drawable as? Animatable)?.start()
        }

        /** These buttons select a blocking rule, not a transient network status. */
        private fun bindModeControls(appInfo: AppInfo) {
            modeControls.visibility = if (isHybridMode) View.VISIBLE else View.GONE
            val canEdit = isHybridMode && selectionEnabled && appInfo.isSelectable
            val primary = MaterialColors.getColor(itemView, android.R.attr.colorPrimary)
            val onPrimary = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnPrimary)
            val inactiveColor = MaterialColors.getColor(itemView, com.google.android.material.R.attr.colorOnSurfaceVariant)

            fun bindRule(button: MaterialButton, mode: Int, description: Int) {
                val active = appInfo.isSelected && appInfo.appFirewallMode == mode
                val color = if (active) onPrimary else inactiveColor
                button.isSelected = active
                button.backgroundTintList = android.content.res.ColorStateList.valueOf(if (active) primary else Color.TRANSPARENT)
                button.iconTint = android.content.res.ColorStateList.valueOf(color)
                button.setTextColor(color)
                button.contentDescription = itemView.context.getString(description, appInfo.appName)
                button.setOnClickListener(if (canEdit) View.OnClickListener {
                    if (!active) onAppClick(appInfo.copy(isSelected = true, appFirewallMode = mode))
                } else null)
                button.isEnabled = canEdit
                button.isClickable = canEdit
                button.alpha = if (canEdit) 1f else 0.45f
            }

            bindRule(screenOffButton, FirewallTargets.APP_MODE_SCREEN_LOCK, R.string.hail_fw_rule_screen_off_description)
            bindRule(foregroundButton, FirewallTargets.APP_MODE_SMART_FOREGROUND, R.string.hail_fw_rule_foreground_only_description)
            bindRule(alwaysButton, FirewallTargets.APP_MODE_INHERIT, R.string.hail_fw_rule_always_description)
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
                    .setInterpolator(OvershootInterpolator())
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
                itemView.setOnClickListener { onAppClick(toggled) }
                appSwitch.setOnClickListener { onAppClick(toggled) }
                appSwitch.setOnLongClickListener { onAppSwitchLongClick(appInfo); true }
                return
            }

            appSwitch.isEnabled = false
            appSwitch.setOnLongClickListener(null)
            appSwitch.alpha = 0.4f

            val explainUnsupported = selectionEnabled && !blockable
            itemView.isClickable = explainUnsupported
            if (explainUnsupported) {
                itemView.setOnClickListener {
                    val message = when {
                        appInfo.vpnLocked -> R.string.hail_fw_vpn_other_profiles_unsupported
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
                itemView.setOnClickListener(null)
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

    private companion object {
        const val FAVORITE_FADE_IN_MS = 260L
        const val FAVORITE_FADE_OUT_MS = 160L
        const val FAVORITE_SCALE_FROM = 0.4f
        const val SELECTION_ANIM_MS = 220L
        val SWITCH_ICONS = listOf(
            intArrayOf(R.drawable.hail_fw_circle_block_24dp, R.drawable.hail_fw_circle_24dp, R.drawable.hail_fw_avd_slash_draw, R.drawable.hail_fw_avd_slash_erase),
            intArrayOf(R.drawable.hail_fw_mobile_circle_block_24dp, R.drawable.hail_fw_mobile_circle_24dp, R.drawable.hail_fw_avd_mobile_draw, R.drawable.hail_fw_avd_mobile_erase),
            intArrayOf(R.drawable.hail_fw_wifi_circle_block_24dp, R.drawable.hail_fw_wifi_circle_24dp, R.drawable.hail_fw_avd_wifi_draw, R.drawable.hail_fw_avd_wifi_erase)
        )
        val SCOPE_IN = listOf(
            intArrayOf(),
            intArrayOf(R.drawable.hail_fw_avd_mobile_bars_in_block, R.drawable.hail_fw_avd_mobile_bars_in),
            intArrayOf(R.drawable.hail_fw_avd_wifi_arcs_in_block, R.drawable.hail_fw_avd_wifi_arcs_in)
        )
        val SCOPE_OUT = listOf(
            intArrayOf(),
            intArrayOf(R.drawable.hail_fw_avd_mobile_bars_out_block, R.drawable.hail_fw_avd_mobile_bars_out),
            intArrayOf(R.drawable.hail_fw_avd_wifi_arcs_out_block, R.drawable.hail_fw_avd_wifi_arcs_out)
        )
    }
}
