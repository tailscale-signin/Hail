package com.aistra.hail.ui.home

import android.os.Bundle
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.AppManager
import com.aistra.hail.R
import com.aistra.hail.app.HailData.tags
import com.aistra.hail.databinding.FragmentHomeBinding
import com.aistra.hail.extensions.applyDefaultInsetter
import com.aistra.hail.extensions.isLandscape
import com.aistra.hail.extensions.isRtl
import com.aistra.hail.extensions.paddingRelative
import com.aistra.hail.ui.main.MainFragment
import com.google.android.material.tabs.TabLayoutMediator
import com.aistra.hail.firewall.repo.FirewallStateRepository
import com.aistra.hail.firewall.ui.ProtectionDetailsDialog
import com.aistra.hail.firewall.ui.ProtectionPresentation
import com.aistra.hail.firewall.utils.ProtectionSnapshot
import com.aistra.hail.firewall.utils.ProtectionSnapshots
import com.aistra.hail.ui.showActionFeedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class HomeFragment : MainFragment() {
    var multiselect: Boolean = false
    val selectedList: MutableList<AppInfo> = mutableListOf()
    private var _binding: FragmentHomeBinding? = null
    val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        if (tags.size == 1) binding.tabs.isVisible = false
        binding.pager.adapter = HomeAdapter(this)
        TabLayoutMediator(binding.tabs, binding.pager) { tab, position ->
            tab.text = tags[position].first
        }.attach()
        binding.tabs.applyDefaultInsetter { paddingRelative(isRtl, start = !activity.isLandscape, end = true) }
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.protectionStatus.isVisible = Build.VERSION.SDK_INT >= 30
        binding.bulkPreview.setOnClickListener { binding.bulkPreview.isVisible = false }
        binding.undoFreeze.setOnClickListener {
            if (!AppManager.canUndoLastExplicitFreeze()) {
                refreshUndo()
                binding.root.showActionFeedback(getString(R.string.home_undo_unavailable))
                return@setOnClickListener
            }
            binding.undoFreeze.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val result = AppManager.undoLastExplicitFreeze()
                    if (result == null) _binding?.root?.showActionFeedback(getString(R.string.home_undo_unavailable))
                    else if (result.failed.isNotEmpty() || result.firewallFailures.isNotEmpty())
                        _binding?.root?.showActionFeedback(getString(R.string.home_undo_failed))
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (_: Exception) {
                    _binding?.root?.showActionFeedback(getString(R.string.home_undo_failed))
                } finally { refreshUndo() }
            }
        }
        if (Build.VERSION.SDK_INT >= 30) viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val repository = FirewallStateRepository(requireContext().applicationContext)
                try {
                    repository.state.collect { renderProtection(ProtectionSnapshots.capture(requireContext())) }
                } finally { repository.close() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUndo()
    }

    fun renderProtection(snapshot: ProtectionSnapshot) {
        val current = _binding ?: return
        ProtectionPresentation.bindSummary(current.protectionStatus, snapshot) {
            ProtectionDetailsDialog.showSummary(requireContext(), viewLifecycleOwner)
        }
    }

    fun refreshUndo() {
        _binding?.undoFreeze?.apply {
            isVisible = AppManager.canUndoLastExplicitFreeze()
            isEnabled = isVisible
        }
    }

    fun showBulkPreview(text: String) {
        _binding?.bulkPreview?.apply {
            this.text = text
            contentDescription = getString(R.string.home_bulk_preview_dismiss, text)
            isVisible = true
        }
    }

    override fun onDestroyView() {
        multiselect = false
        selectedList.clear()
        super.onDestroyView()
        _binding = null
    }
}
