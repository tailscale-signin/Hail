package com.aistra.hail.ui.apps

import android.content.pm.ApplicationInfo
import android.view.View
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.CompoundButton
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.appcompat.widget.TooltipCompat
import com.aistra.hail.R
import com.aistra.hail.databinding.ItemAppsBinding
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerRepository
import com.aistra.hail.firewall.trackers.ui.TrackerPresentation
import com.aistra.hail.firewall.ui.ProtectionPresentation
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.ProtectionSnapshot
import com.aistra.hail.utils.AppIconCache
import com.aistra.hail.utils.HPackages
import kotlinx.coroutines.Job

class AppsAdapter : ListAdapter<InstalledRow, AppsAdapter.ViewHolder>(DIFF) {
    data class Changes(val selection: Boolean, val appearance: Boolean, val privacy: Boolean = false)

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<InstalledRow>() {
            override fun areItemsTheSame(
                oldItem: InstalledRow, newItem: InstalledRow
            ): Boolean = oldItem.info.packageName == newItem.info.packageName

            override fun areContentsTheSame(oldItem: InstalledRow, newItem: InstalledRow): Boolean =
                sameIconSource(oldItem, newItem) && oldItem.copy(info = newItem.info) == newItem

            override fun getChangePayload(oldItem: InstalledRow, newItem: InstalledRow): Any? {
                if (!sameIconSource(oldItem, newItem)) return null
                if (oldItem.copy(info = newItem.info, checked = newItem.checked,
                        frozen = newItem.frozen, grayscale = newItem.grayscale,
                        trackerResult = newItem.trackerResult, trackerRevision = newItem.trackerRevision) != newItem) return null
                return Changes(oldItem.checked != newItem.checked,
                    oldItem.frozen != newItem.frozen || oldItem.grayscale != newItem.grayscale,
                    oldItem.trackerResult != newItem.trackerResult || oldItem.trackerRevision != newItem.trackerRevision)
            }
        }

        private fun sameIconSource(old: InstalledRow, new: InstalledRow) =
            old.info.sourceDir == new.info.sourceDir && old.info.icon == new.info.icon
    }

    lateinit var onItemClickListener: OnItemClickListener
    lateinit var onItemCheckedChangeListener: OnItemCheckedChangeListener
    var onTrackerClick: ((InstalledRow) -> Unit)? = null
    var onProtectionClick: ((InstalledRow) -> Unit)? = null
    private var protection: ProtectionSnapshot? = null
    private object ProtectionPayload
    private object BatteryPayload
    private var batteryPackages = emptySet<String>()

    fun setBatteryPackages(packages: Set<String>) {
        val previous = batteryPackages
        if (previous == packages) return
        batteryPackages = packages
        currentList.forEachIndexed { index, row ->
            val pkg = row.info.packageName
            if ((pkg in previous) != (pkg in packages)) notifyItemChanged(index, BatteryPayload)
        }
    }

    fun setProtectionSnapshot(snapshot: ProtectionSnapshot) {
        val previous = protection
        if (previous?.revision == snapshot.revision) return
        protection = snapshot
        currentList.forEachIndexed { index, row ->
            val key = AppKey.of(HPackages.myUserId, row.info.packageName)
            if (previous?.target(key) != snapshot.target(key)) notifyItemChanged(index, ProtectionPayload)
        }
    }
    private val expandedGuidance = mutableSetOf<String>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        ItemAppsBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val info = currentList[position]
        holder.bindInfo(info)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === BatteryPayload }) {
            holder.bindBattery(getItem(position))
            return
        }
        if (payloads.isNotEmpty() && payloads.all { it === ProtectionPayload }) {
            holder.bindProtection(getItem(position))
            return
        }
        val changes = payloads.filterIsInstance<Changes>()
        if (changes.size != payloads.size || changes.isEmpty()) return onBindViewHolder(holder, position)
        holder.bindChanges(getItem(position), Changes(changes.any { it.selection }, changes.any { it.appearance }, changes.any { it.privacy }))
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.loadIconJob?.cancel()
        super.onViewRecycled(holder)
    }

    inner class ViewHolder(private val binding: ItemAppsBinding) : RecyclerView.ViewHolder(binding.root) {
        private val nameColors = binding.appName.textColors
        private val riskColors = binding.appRisk.textColors
        var loadIconJob: Job? = null
        lateinit var info: ApplicationInfo
        private val pkg get() = info.packageName

        /**
         * Flag that view data is being updated to avoid triggering the event.
         * */
        private var updating = false

        init {
            binding.root.apply {
                setOnClickListener { onItemClickListener.onItemClick(binding.appStar) }
                isLongClickable = true
            }
            binding.appStar.setOnCheckedChangeListener { button, isChecked ->
                if (!updating) onItemCheckedChangeListener.onItemCheckedChange(button, isChecked, pkg)
            }
        }

        fun bindChanges(row: InstalledRow, changes: Changes) {
            updating = true
            info = row.info
            if (changes.appearance) {
                AppIconCache.applyFilter(binding.appIcon, row.grayscale && row.frozen, darken = row.frozen)
                bindAppearance(row)
            }
            if (changes.selection) binding.appStar.isChecked = row.checked
            if (changes.privacy) bindPrivacy(row)
            updating = false
        }

        private fun bindAppearance(row: InstalledRow) {
            val frozen = row.frozen
            binding.appName.apply {
                val name = row.label
                text = if (!row.grayscale && frozen) "❄️$name" else name
                isEnabled = !row.grayscale || !frozen
                setTextColor(nameColors)
            }
            bindProtection(row)
            bindBattery(row)
        }

        fun bindBattery(row: InstalledRow) {
            binding.appBatteryBadge.isVisible = row.installed && row.info.packageName in batteryPackages
        }

        fun bindProtection(row: InstalledRow) {
            val context = binding.root.context
            val target = protection?.target(AppKey.of(HPackages.myUserId, row.info.packageName))
            val operation = context.getString(if (row.frozen) R.string.app_state_frozen else R.string.app_state_available)
            binding.appDesc.apply {
                text = if (target == null) operation else "$operation · ${ProtectionPresentation.stateLabel(context, target)}"
                TooltipCompat.setTooltipText(this, row.info.packageName)
                contentDescription = context.getString(com.aistra.hail.firewall.R.string.hail_protection_row_details, row.label, text)
                setOnClickListener { onProtectionClick?.invoke(row) }
                isClickable = onProtectionClick != null
                isFocusable = isClickable
                isEnabled = true
            }
        }

        private fun bindPrivacy(row: InstalledRow) {
            val context = binding.root.context
            TrackerPresentation.bindDetected(binding.appPrivacyLabels, context, row.trackerResult) { onTrackerClick?.invoke(row) }
            if (row.trackerResult == null && TrackerPreferences.automaticScanning(context)) {
                TrackerRepository.request(context, pkg, HPackages.myUserId, priority = true)
            }
        }

        fun bindInfo(row: InstalledRow) {
            updating = true
            info = row.info
            loadIconJob?.cancel()
            val frozen = row.frozen

            binding.appIcon.apply {
                loadIconJob = AppIconCache.loadIconBitmapAsync(
                    context, info, HPackages.myUserId, this, row.grayscale && frozen, darken = frozen
                )
            }
            bindAppearance(row)
            bindPrivacy(row)
            binding.appRisk.apply {
                text = AppRiskPresentation.label(context, row.risk)
                setTextColor(AppRiskPresentation.colors(context, row.risk.level, riskColors))
            }
            binding.appRiskReason.text = AppRiskPresentation.explanation(binding.root.context, row.risk)
            fun showGuidance() {
                val expanded = pkg in expandedGuidance
                binding.appRiskReason.visibility = if (expanded) View.VISIBLE else View.GONE
                binding.appRisk.apply {
                    val icon = AppCompatResources.getDrawable(context,
                        if (expanded) R.drawable.ic_guidance_collapse else R.drawable.ic_guidance_expand)?.mutate()
                    icon?.let { DrawableCompat.setTint(it, currentTextColor) }
                    setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, icon, null)
                    val action = context.getString(if (expanded) R.string.app_guidance_collapse else R.string.app_guidance_expand)
                    ViewCompat.setStateDescription(this, context.getString(
                        if (expanded) R.string.app_guidance_expanded else R.string.app_guidance_collapsed))
                    ViewCompat.replaceAccessibilityAction(this,
                        AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK, action) { view, _ ->
                        view.performClick()
                    }
                }
            }
            binding.appRisk.setOnClickListener {
                if (!expandedGuidance.remove(pkg)) expandedGuidance.add(pkg)
                showGuidance()
            }
            showGuidance()
            binding.appStar.isChecked = row.checked
            updating = false
        }
    }

    interface OnItemClickListener {
        fun onItemClick(buttonView: CompoundButton)
    }

    interface OnItemCheckedChangeListener {
        fun onItemCheckedChange(buttonView: CompoundButton, isChecked: Boolean, packageName: String)
    }
}
