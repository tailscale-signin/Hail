package com.aistra.hail.ui.apps

import android.content.pm.ApplicationInfo
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.CompoundButton
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.aistra.hail.R
import com.aistra.hail.databinding.ItemAppsBinding
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerRepository
import com.aistra.hail.firewall.trackers.ui.TrackerPresentation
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
    private val expandedGuidance = mutableSetOf<String>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        ItemAppsBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val info = currentList[position]
        holder.bindInfo(info)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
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
            binding.appDesc.apply {
                text = pkg
                isEnabled = !row.grayscale || !frozen
            }
        }

        private fun bindPrivacy(row: InstalledRow) {
            val context = binding.root.context
            TrackerPresentation.bind(binding.appPrivacyLabels, context, row.trackerResult) { onTrackerClick?.invoke(row) }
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
            binding.appRiskReason.apply {
                text = AppRiskPresentation.explanation(context, row.risk)
                fun showGuidance() {
                    val expanded = pkg in expandedGuidance
                    maxLines = if (expanded) Int.MAX_VALUE else 2
                    ellipsize = if (expanded) null else TextUtils.TruncateAt.END
                }
                showGuidance()
                setOnClickListener {
                    if (!expandedGuidance.remove(pkg)) expandedGuidance.add(pkg)
                    showGuidance()
                }
                ViewCompat.replaceAccessibilityAction(this,
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                    context.getString(R.string.app_risk_description_toggle)) { view, _ ->
                    view.performClick()
                }
            }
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
