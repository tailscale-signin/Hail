package com.aistra.hail.ui.home

import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.core.view.isVisible
import com.aistra.hail.rog.power.BatteryBadgePolicy
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.AppRisk
import com.aistra.hail.databinding.ItemHomeBinding
import com.aistra.hail.utils.AppIconCache
import com.aistra.hail.utils.HPackages.myUserId
import kotlinx.coroutines.Job

data class HomeRow(val info: AppInfo, val application: ApplicationInfo?, val label: String,
                   val state: AppInfo.State, val pinned: Boolean, val whitelisted: Boolean,
                   val selected: Boolean, val grayscale: Boolean, val fontSize: Float,
                   val risk: AppRisk = AppRisk(), val firewallBlocked: Boolean = false, val iconVersion: Long = 0,
                   val firewallPending: Boolean = false,
                   val batteryManaged: Boolean = false, val batteryPaused: Boolean = false, val batteryActive: Boolean = false)

class PagerAdapter : ListAdapter<HomeRow, PagerAdapter.ViewHolder>(DIFF) {
    data class Changes(val appearance: Boolean, val label: Boolean, val firewall: Boolean, val battery: Boolean = false)
    private object PendingPayload
    private var pendingPackages: Set<String> = emptySet()

    /** Do not change the frozen icon/state until authoritative readback arrives. */
    fun setPendingPackages(packages: Set<String>) {
        if (pendingPackages == packages) return
        val changed = (pendingPackages - packages) + (packages - pendingPackages)
        pendingPackages = packages.toSet()
        currentList.forEachIndexed { index, row ->
            if (row.info.packageName in changed) notifyItemChanged(index, PendingPayload)
        }
    }

    private fun bindPending(holder: ViewHolder, row: HomeRow) {
        holder.binding.appIcon.alpha = if (row.info.packageName in pendingPackages) 0.65f else 1f
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<HomeRow>() {
            override fun areItemsTheSame(oldItem: HomeRow, newItem: HomeRow) = oldItem.info == newItem.info
            override fun areContentsTheSame(oldItem: HomeRow, newItem: HomeRow) =
                sameIconSource(oldItem, newItem) && oldItem.copy(application = newItem.application) == newItem

            override fun getChangePayload(oldItem: HomeRow, newItem: HomeRow): Any? {
                if (!sameIconSource(oldItem, newItem)) return null
                // Moving a pin does not change its pixels. Risk data is not rendered by the Home row.
                if (oldItem.copy(application = newItem.application, state = newItem.state,
                        selected = newItem.selected, whitelisted = newItem.whitelisted,
                        grayscale = newItem.grayscale, firewallBlocked = newItem.firewallBlocked,
                        firewallPending = newItem.firewallPending,
                        batteryManaged = newItem.batteryManaged, batteryPaused = newItem.batteryPaused, batteryActive = newItem.batteryActive,
                        pinned = newItem.pinned, risk = newItem.risk) != newItem) return null
                val appearance = oldItem.state != newItem.state || oldItem.grayscale != newItem.grayscale
                return Changes(appearance, appearance || oldItem.selected != newItem.selected ||
                    oldItem.whitelisted != newItem.whitelisted,
                    oldItem.firewallBlocked != newItem.firewallBlocked ||
                        oldItem.firewallPending != newItem.firewallPending || oldItem.state != newItem.state,
                    oldItem.batteryManaged != newItem.batteryManaged ||
                        oldItem.batteryPaused != newItem.batteryPaused ||
                        oldItem.batteryActive != newItem.batteryActive || oldItem.state != newItem.state)
            }
        }

        private fun sameIconSource(old: HomeRow, new: HomeRow) =
            (old.application == null) == (new.application == null) &&
                old.application?.sourceDir == new.application?.sourceDir && old.application?.icon == new.application?.icon
    }

    lateinit var onItemClickListener: OnItemClickListener
    lateinit var onItemLongClickListener: OnItemLongClickListener
    val apps get() = currentList.map { it.info }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        ItemHomeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    ).also { holder ->
        holder.binding.root.setOnClickListener { holder.bound?.let { onItemClickListener.onItemClick(it.info) } }
        holder.binding.root.setOnLongClickListener {
            holder.bound?.let { onItemLongClickListener.onItemLongClick(it.info) } ?: false
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val row = getItem(position)
        holder.bound = row
        holder.iconJob?.cancel()
        with(holder.binding) {
            if (row.application != null) {
                holder.iconJob = AppIconCache.loadIconBitmapAsync(root.context, row.application, myUserId, appIcon,
                    row.grayscale && (row.state == AppInfo.State.FROZEN || row.state == AppInfo.State.NOT_INSTALLED),
                    darken = row.state == AppInfo.State.FROZEN)
            } else {
                appIcon.setImageDrawable(root.context.packageManager.defaultActivityIcon)
            }
            appName.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            appName.setTextSize(TypedValue.COMPLEX_UNIT_SP, row.fontSize)
            appAvailability.setText(com.aistra.hail.R.string.package_unavailable)
        }
        bindChanges(holder, row, Changes(appearance = true, label = true, firewall = true, battery = true))
        bindPending(holder, row)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        val row = getItem(position)
        if (payloads.isEmpty() || payloads.any { it !is Changes && it !== PendingPayload })
            return onBindViewHolder(holder, position)
        val changes = payloads.filterIsInstance<Changes>()
        holder.bound = row
        if (changes.isNotEmpty()) bindChanges(holder, row, Changes(changes.any { it.appearance },
            changes.any { it.label }, changes.any { it.firewall }, changes.any { it.battery }))
        bindPending(holder, row)
    }

    private fun bindChanges(holder: ViewHolder, row: HomeRow, changes: Changes) = with(holder.binding) {
        val frozen = row.state == AppInfo.State.FROZEN
        val dim = frozen || row.state == AppInfo.State.NOT_INSTALLED
        if (changes.appearance) {
            AppIconCache.applyFilter(appIcon, row.grayscale && dim, darken = frozen)
            appName.isEnabled = !row.grayscale || row.state != AppInfo.State.NOT_INSTALLED
            appAvailability.isVisible = row.state == AppInfo.State.NOT_FOUND
            if (frozen) {
                val color = holder.nameColors.getColorForState(appName.drawableState, holder.nameColors.defaultColor)
                appName.setTextColor(Color.argb(Color.alpha(color), Color.red(color) / 2,
                    Color.green(color) / 2, Color.blue(color) / 2))
            } else appName.setTextColor(holder.nameColors)
        }
        if (changes.label) {
            appName.text = buildString {
                if (row.selected) append("✓ ")
                if (!row.grayscale && dim) append("❄️")
                if (row.whitelisted) append("🔒")
                append(row.label)
            }
            root.isSelected = row.selected
        }
        if (changes.battery) {
            appBatteryBadge.isVisible = BatteryBadgePolicy.visible(row.batteryManaged, row.batteryPaused, row.state.unavailable)
            appBatteryBadge.alpha = if (row.batteryActive) 1f else 0.65f
            appBatteryBadge.contentDescription = root.context.getString(if (row.batteryActive)
                com.aistra.hail.R.string.rog_battery_badge_confirmed else com.aistra.hail.R.string.rog_battery_badge_description)
        }
        if (changes.firewall) {
            appFirewallBadge.isVisible = row.firewallPending || (row.firewallBlocked && !row.state.unavailable)
            appFirewallBadge.setImageResource(if (row.firewallPending) com.aistra.hail.R.drawable.ic_firewall_pending
                else com.aistra.hail.R.drawable.ic_firewall_badge)
            appFirewallBadge.contentDescription = root.context.getString(if (row.firewallPending)
                com.aistra.hail.R.string.firewall_pending_description else com.aistra.hail.R.string.firewall_badge_description)
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.iconJob?.cancel()
        holder.bound = null
        super.onViewRecycled(holder)
    }

    class ViewHolder(val binding: ItemHomeBinding) : RecyclerView.ViewHolder(binding.root) {
        var iconJob: Job? = null
        var bound: HomeRow? = null
        val nameColors = binding.appName.textColors
    }

    interface OnItemClickListener { fun onItemClick(info: AppInfo) }
    interface OnItemLongClickListener { fun onItemLongClick(info: AppInfo): Boolean }
}
