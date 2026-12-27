package com.aistra.hail.ui.home

import android.os.Bundle
import com.aistra.hail.rog.RogDevice
import com.aistra.hail.rog.power.BatterySaverRuntime
import android.os.Build
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.ProtectionSnapshots
import com.aistra.hail.firewall.utils.ProtectionState
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.repo.FirewallStateRepository
import android.provider.Settings
import android.text.InputType
import android.view.*
import android.widget.EditText
import androidx.appcompat.widget.SearchView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.AppMetadataRepository
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailApi.addTag
import com.aistra.hail.app.HailData
import com.aistra.hail.databinding.DialogInputBinding
import com.aistra.hail.databinding.FragmentPagerBinding
import com.aistra.hail.extensions.*
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.ui.BatterySaverActions
import com.aistra.hail.ui.showActionFeedback
import com.aistra.hail.ui.FreezeFeedback
import com.aistra.hail.app.FreezeActionException
import com.aistra.hail.ui.theme.AppTheme
import com.aistra.hail.utils.*
import com.aistra.hail.work.HWork
import com.google.android.material.color.MaterialColors
import com.aistra.hail.ui.PrivateDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import java.text.Collator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

class PagerFragment : MainFragment(), PagerAdapter.OnItemClickListener, PagerAdapter.OnItemLongClickListener,
    MenuProvider {
    private val battery = BatterySaverActions(this)
    private var batteryMenu: MenuItem? = null
    private var query = ""
    private var requestedQuery = ""
    private var renderedQuery: String? = null
    private var submittedRows: List<HomeRow> = emptyList()
    private var submittedQuery: String? = null
    private var _binding: FragmentPagerBinding? = null
    private val binding get() = _binding!!
    private lateinit var pagerAdapter: PagerAdapter
    private val launchingPackages = mutableSetOf<String>()
    private var listJob: Job? = null
    private var queryJob: Job? = null
    private var metadata: AppMetadataRepository.Snapshot? = null
    private val refreshRequests = ListRefreshRequests()
    private var baseRows: Pair<Pair<AppMetadataRepository.Snapshot, List<HomeRow>>, List<HomeRow>>? = null
    private var lastLoggedView: Pair<String, String>? = null
    private var operations = 0
    private var observedActionCompletions = 0L
    private val fabOwner = Any()
    private val revealFreeze = Runnable {
        val host = getActivity() as? MainActivity ?: return@Runnable
        if (isResumed && host.homeActionOwner === fabOwner && host.fab.tag == true &&
            _binding?.recyclerView?.scrollState == RecyclerView.SCROLL_STATE_IDLE) host.fab.show()
    }
    private val activeOperations get() = operations + activity.homeActions.state.value.active
    private var multiselect: Boolean
        set(value) {
            (parentFragment as HomeFragment).multiselect = value
        }
        get() = (parentFragment as HomeFragment).multiselect
    private val selectedList get() = (parentFragment as HomeFragment).selectedList
    private val tabs: TabLayout? get() = (parentFragment as? HomeFragment)?.binding?.tabs
    private val adapter: HomeAdapter? get() = (parentFragment as? HomeFragment)?.binding?.pager?.adapter as? HomeAdapter
    private val tag: Pair<String, Int>? get() {
        val id = arguments?.getInt(HomeAdapter.TAG_ID) ?: return null
        return HailData.tags.firstOrNull { it.second == id }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        _binding = FragmentPagerBinding.inflate(inflater, container, false)
        pagerAdapter = PagerAdapter().apply {
            onItemClickListener = this@PagerFragment
            onItemLongClickListener = this@PagerFragment
        }
        childFragmentManager.setFragmentResultListener(PackageStatusDialog.RESULT, viewLifecycleOwner) { _, result ->
            result.getString(PackageStatusDialog.REMOVE)?.let { removeCheckedApp(it) }
            updateCurrentList()
        }
        binding.recyclerView.run {
            layoutManager = GridLayoutManager(
                activity, resources.getInteger(
                    if (HailData.compactIcon) R.integer.home_span_compact else R.integer.home_span
                )
            )
            adapter = pagerAdapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    super.onScrollStateChanged(recyclerView, newState)
                    if (!isResumed || activity.homeActionOwner !== fabOwner) return
                    activity.fab.removeCallbacks(revealFreeze)
                    when (newState) {
                        RecyclerView.SCROLL_STATE_IDLE -> activity.fab.postDelayed(revealFreeze, 260L)
                        RecyclerView.SCROLL_STATE_DRAGGING -> activity.fab.hide()
                    }
                }
            })
            applyDefaultInsetter { paddingRelative(isRtl, bottom = isLandscape) }

        }

        binding.refresh.apply {
            setOnRefreshListener {
                updateCurrentList(forceRefresh = true, origin = "pull_refresh")
            }
            applyDefaultInsetter { marginRelative(isRtl, start = !isLandscape, end = true) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                AppMetadataRepository.invalidations.collect {
                    if (activeOperations == 0) updateCurrentList(origin = "metadata_invalidated")
                }
            }
        }
        if (RogDevice.isAsus) {
            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    BatterySaverRuntime.state.collect { if (_binding != null) updateCurrentList(refreshMetadata = false, origin = "battery_policy") }
                }
            }
            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    var previous: Triple<Boolean, Int?, Long>? = null
                    ShizukuConnection.state.collect { connection ->
                        val identity = Triple(connection.ready, connection.uid, connection.generation)
                        if (identity != previous) {
                            previous = identity
                            if (_binding != null) updateCurrentList(refreshMetadata = false, origin = "rog_power_session")
                        }
                    }
                }
            }
        }
        val actions = activity.homeActions
        observedActionCompletions = actions.state.value.completed
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                actions.state.collect { state ->
                    val completed = state.completed != observedActionCompletions
                    observedActionCompletions = state.completed
                    pagerAdapter.setPendingPackages(state.pendingPackages + launchingPackages)
                    // A replacement view observes completion too; the action's original binding
                    // is deliberately not used to deliver feedback or refresh the new view.
                    if (completed && activeOperations == 0) updateCurrentList(origin = "action_complete")
                    if (completed) (parentFragment as? HomeFragment)?.refreshUndo()
                    updateActionControls()
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    val repository = FirewallStateRepository(app)
                    try {
                        repository.state.collect {
                            if (activeOperations == 0 && _binding != null)
                                updateCurrentList(refreshMetadata = false, origin = "firewall_state")
                        }
                    } finally {
                        repository.close()
                    }
                }
            }
        }
        return binding.root
    }

    override fun onResume() {
        super.onResume()
        observedActionCompletions = activity.homeActions.state.value.completed
        updateCurrentList(refreshRoles = true, origin = "resume")
        app.setAutoFreezeService()
        updateBarTitle()
        activity.appbar.setLiftOnScrollTargetView(binding.recyclerView)
        tabs?.let { tabLayout ->
            tabLayout.getTabAt(tabLayout.selectedTabPosition)?.view?.setOnLongClickListener {
                if (isResumed) showTagDialog()
                true
            }
        }
        activity.homeActionOwner = fabOwner
        if (activity.fab.tag == true) activity.fab.show()
        activity.fab.setOnClickListener {
            if (!resultsReady()) return@setOnClickListener
            setListFrozen(true, currentApps(), skipWhitelisted = true, source = "home_freeze_button")
        }
        activity.fab.setOnLongClickListener {
            setListFrozen(true, source = "home_freeze_button_long_press")
            true
        }
        updateActionControls()
    }

    private fun updateCurrentList(refreshMetadata: Boolean = true, forceRefresh: Boolean = false,
                                  refreshRoles: Boolean = false, origin: String = "home_change") {
        refreshRequests.request(refreshMetadata, forceRefresh, refreshRoles, origin)
        if (_binding == null || listJob?.isActive == true) return
        // One consumer owns the shared load. State notifications never cancel and resubmit
        // its role/metadata invalidations; newer requirements remain in the mailbox.
        val worker = viewLifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            while (_binding != null) {
                val request = refreshRequests.take() ?: break
                try {
                    if (!renderCurrentList(request)) {
                        // Preserve force/role requirements for the next event without
                        // spinning on a backend that is currently unavailable.
                        refreshRequests.restore(request)
                        break
                    }
                } catch (cancelled: CancellationException) {
                    refreshRequests.restore(request)
                    throw cancelled
                }
            }
        }
        listJob = worker
        worker.start()
    }

    private suspend fun renderCurrentList(request: ListRefreshRequests.Request): Boolean {
        val trace = DecisionLog.begin("home", "refresh", HailData.workingMode)
        val loggingView = trace?.let { it.session to HailData.workingMode }
        trace?.event("refresh_started", null, "origin" to request.origins.joinToString(","), "resumed" to isResumed,
            "refreshMetadata" to request.metadata, "forceRefresh" to request.force,
            "refreshRoles" to request.roles)
        try {
            val source = if (request.metadata || metadata == null)
                AppMetadataRepository.snapshot(request.force, refreshRoles = request.roles)
                else requireNotNull(metadata)
            val reused = source === metadata
            metadata = source
            // Read current presentation inputs after the load. A firewall/search event
            // during that load is already covered; it does not need another snapshot.
            refreshRequests.consumePresentation()
            val search = AppSearchIndex.Query(query, HailData.fuzzySearch, HailData.nineKeySearch)
            val id = tag?.second
            val gray = HailData.grayscaleIcon
            val font = HailData.homeFontSize
            val members = HailData.checkedList.filter { query.isNotEmpty() || id in it.tagIdList }.map {
                HomeRow(it, null, "", AppInfo.State.NOT_FOUND, it.pinned, it.whitelisted, false, gray, font)
            }
            trace?.event("metadata_ready", null, "entries" to source.entries.size,
                "sameSnapshot" to reused,
                "snapshotAgeMs" to (android.os.SystemClock.elapsedRealtime() - source.capturedAt))
            val baseKey = source to members
            val previousRows = baseRows
            val ordered = previousRows?.takeIf { it.first == baseKey }?.second ?: withContext(Dispatchers.IO) {
                // A freeze changes state, not membership, pins or label order. Reuse the
                // last ordering on state-only deltas, but sort again after a label change.
                val previous = previousRows?.takeIf {
                    it.first.first.key == source.key && it.first.second == members
                }?.second
                var orderChanged = previous == null
                val updated = (previous ?: members).map { row ->
                    ensureActive()
                    val entry = source.entries[row.info.packageName]
                    val label = entry?.label ?: row.info.packageName
                    if (row.label != label) orderChanged = true
                    row.copy(application = entry?.info, label = label,
                        state = entry?.state ?: AppInfo.State.NOT_FOUND, risk = entry?.risk ?: com.aistra.hail.app.AppRisk(),
                        iconVersion = entry?.iconVersion ?: AppIconCache.version(row.info.packageName))
                }
                if (!orderChanged) updated else {
                    val collator = Collator.getInstance()
                    updated.sortedWith(compareByDescending<HomeRow> { it.pinned }
                        .thenComparator { a, b -> collator.compare(a.label, b.label) })
                }
            }.also { baseRows = baseKey to it }
            val protection = if (Build.VERSION.SDK_INT >= 30) ProtectionSnapshots.capture(app) else null
            protection?.let { (parentFragment as? HomeFragment)?.renderProtection(it) }
            (parentFragment as? HomeFragment)?.refreshUndo()
            val power = BatterySaverRuntime.state.value
            val managedApps = power.apps.filter { it.enabled }.associateBy { it.pkg }
            val rows = withContext(Dispatchers.Default) {
                ordered.mapNotNull { row ->
                    ensureActive()
                    val pkg = row.info.packageName
                    val index = source.entries[pkg]?.search ?: AppSearchIndex(pkg, row.label)
                    if (!index.matches(search)) return@mapNotNull null
                    val target = protection?.target(AppKey.of(HPackages.myUserId, pkg))
                    row.copy(batteryManaged = pkg in managedApps,
                        batteryPaused = (managedApps[pkg]?.exemptUntil ?: 0L) > 0L,
                        batteryActive = pkg in managedApps && power.foreground == pkg && power.ultraConfirmed, firewallBlocked = target?.verified == true,
                        firewallPending = target?.pendingRelease == true || target?.state in
                            setOf(ProtectionState.PENDING, ProtectionState.UNSUPPORTED, ProtectionState.UNVERIFIED),
                        iconVersion = maxOf(row.iconVersion, AppIconCache.displayVersion(pkg)))
                }
            }
            // A newer search, package change or firewall event wins before publishing rows.
            if (refreshRequests.hasPending) {
                trace?.event("refresh_coalesced", null, "reason" to "Newer list state is pending")
                return true
            }
            val previous = if (trace != null && lastLoggedView == loggingView)
                pagerAdapter.currentList.associate { it.info.packageName to it.state } else emptyMap()
            rows.forEach { row ->
                if (trace != null && previous[row.info.packageName] != row.state) {
                    val entry = source.entries[row.info.packageName]
                    trace.event("home_row", row.info.packageName, "displayedState" to row.state.name,
                        "installedForUser" to entry?.record?.installed, "hasMetadata" to (entry != null),
                        "system" to entry?.info?.let(HPackages::isSystemApp), "reason" to when (row.state) {
                            AppInfo.State.NOT_FOUND -> "No current-user installation evidence"
                            AppInfo.State.NOT_INSTALLED -> "Retained metadata; no installed app for this user"
                            AppInfo.State.FROZEN -> "Package matches the selected frozen-state check"
                            AppInfo.State.UNFROZEN -> "Package is available under the selected mode"
                        })
                }
            }
            trace?.event("list_prepared", null, "managedInView" to members.size, "visible" to rows.size,
                "unavailable" to rows.count { it.state == AppInfo.State.NOT_FOUND },
                "notInstalled" to rows.count { it.state == AppInfo.State.NOT_INSTALLED })
            submittedRows = rows
            submittedQuery = query
            val renderedBinding = binding
            val renderedAdapter = pagerAdapter
            showSelection {
                if (_binding !== renderedBinding || pagerAdapter !== renderedAdapter) return@showSelection
                lastLoggedView = loggingView
                updateActionControls()
                // AsyncListDiffer may skip an obsolete list. Time only a list it actually committed.
                trace?.event("list_displayed", null, "managedInView" to members.size, "visible" to rows.size,
                    "unavailable" to rows.count { it.state == AppInfo.State.NOT_FOUND },
                    "notInstalled" to rows.count { it.state == AppInfo.State.NOT_INSTALLED })
            }
            binding.refresh.isRefreshing = activeOperations > 0
            return true
        } catch (cancelled: CancellationException) {
            trace?.event("refresh_cancelled")
            throw cancelled
        } catch (error: Exception) {
            trace?.error("refresh_failed", null, error)
            HLog.e(error)
            renderedQuery = null
            _binding?.root?.showActionFeedback(getString(R.string.apps_load_failed))
            _binding?.refresh?.isRefreshing = activeOperations > 0
            return false
        }
    }

    private fun postQuery(text: String, immediate: Boolean = false) {
        requestedQuery = text
        queryJob?.cancel()
        queryJob = viewLifecycleOwner.lifecycleScope.launch {
            if (!immediate && text.isNotEmpty()) delay(150)
            if (query == text) return@launch
            query = text
            tabs?.run { isVisible = query.isEmpty() && tabCount > 1 }
            updateCurrentList(refreshMetadata = false, origin = "search")
        }
    }

    private fun showSelection(onCommitted: (() -> Unit)? = null) {
        val owner = _binding ?: return
        val selected = selectedList.toHashSet()
        val rows = submittedRows
        val term = submittedQuery
        pagerAdapter.submitList(rows.map { row ->
            val isSelected = row.info in selected
            if (row.selected == isSelected) row else row.copy(selected = isSelected)
        }) {
            if (_binding !== owner) return@submitList
            renderedQuery = term
            owner.empty.setText(if (term.isNullOrEmpty() && HailData.checkedList.isEmpty())
                R.string.home_empty_setup else R.string.nothing_here)
            owner.empty.isVisible = rows.isEmpty()
            onCommitted?.invoke()
        }
    }

    private fun resultsReady(): Boolean {
        val tagId = tag?.second
        if (requestedQuery == query && renderedQuery == query && tagId != null) {
            val searching = query.isNotEmpty()
            val current = HailData.checkedList.filter { searching || tagId in it.tagIdList }
                .mapTo(hashSetOf()) { it.packageName }
            if (HomeLibrary.matches(pagerAdapter.apps.map { it.packageName }, current, searching)) return true
            updateCurrentList()
        }
        binding.root.showActionFeedback(getString(R.string.apps_wait_for_results))
        return false
    }

    private fun currentApps(): List<AppInfo> {
        if (query.isNotEmpty()) {
            val shown = pagerAdapter.apps.mapTo(hashSetOf()) { it.packageName }
            return HailData.checkedList.filter { it.packageName in shown }
        }
        val id = tag?.second ?: return emptyList()
        return HailData.checkedList.filter { id in it.tagIdList }
    }

    private fun updateActionControls() {
        val current = _binding ?: return
        val host = getActivity() as? MainActivity ?: return
        val busy = operations + host.homeActions.state.value.active > 0
        if (busy || listJob?.isActive != true) current.refresh.isRefreshing = busy
        if (!isResumed || host.homeActionOwner !== fabOwner) return
        val mode = HailData.workingMode
        val user = HPackages.myUserId
        val click = HomeActionGate.Request(currentApps().filterNot { it.whitelisted }
            .mapTo(linkedSetOf()) { it.packageName }, true, mode, user)
        val longClick = HomeActionGate.Request(HailData.checkedList.mapTo(linkedSetOf()) { it.packageName },
            true, mode, user)
        // A different target set, long-press action, or opposite menu action remains available.
        host.fab.isClickable = !host.homeActions.wouldJoin(click)
        host.fab.isLongClickable = !host.homeActions.wouldJoin(longClick)
        host.fab.isEnabled = host.fab.isClickable || host.fab.isLongClickable
    }

    private fun updateBatteryMenu() {
        batteryMenu?.apply {
            isVisible = multiselect && battery.supported
            isEnabled = selectedList.isNotEmpty()
        }
    }

    private fun updateBarTitle() {
        updateBatteryMenu()
        activity.supportActionBar?.title =
            if (multiselect) getString(R.string.msg_selected, selectedList.size.toString())
            else getString(R.string.app_name)
    }

    override fun onItemClick(info: AppInfo) {
        if (multiselect) {
            if (info in selectedList) selectedList.remove(info)
            else selectedList.add(info)
            showSelection()
            updateBarTitle()
            return
        }
        launchApp(info.packageName)
    }

    override fun onItemLongClick(info: AppInfo): Boolean {
        val row = pagerAdapter.currentList.firstOrNull { it.info == info } ?: return false
        if (row.state.unavailable && (!multiselect || info !in selectedList)) {
            DecisionLog.begin("home", "inspect_unavailable", pkg = info.packageName)?.event("status_opened", info.packageName,
                "reason" to "Home row has no current-user installation evidence")
            showPackageStatus(info.packageName)
            return true
        }
        if (info in selectedList) {
            onMultiSelect()
            return true
        }
        val pkg = info.packageName
        val frozen = row.state == AppInfo.State.FROZEN
        val action = getString(if (frozen) R.string.action_unfreeze else R.string.action_freeze)
        val showStatus = row.application?.let {
            HPackages.isSystemApp(it) || (frozen && HailData.workingMode.endsWith(HailData.DISABLE))
        } ?: true
        val entries = resources.getStringArray(R.array.home_action_entries).filter {
                (it != getString(R.string.action_freeze) || !frozen) && (it != getString(R.string.action_unfreeze) || frozen) && (it != getString(
                    R.string.action_pin
                ) || !info.pinned) && (it != getString(R.string.action_unpin) || info.pinned) && (it != getString(
                    R.string.action_whitelist
                ) || !info.whitelisted) && (it != getString(R.string.action_remove_whitelist) || info.whitelisted) && (it != getString(
                    R.string.action_unfreeze_remove_home
                ) || frozen)
            }
        val protectedPowerApp = com.aistra.hail.rog.power.AsusPowerProtection.protected(pkg, RogDevice.isAsus)
        val visibleEntries = if (protectedPowerApp) entries.filter {
            it != getString(R.string.action_freeze) && it != getString(R.string.action_deferred_task) &&
                it != getString(R.string.action_unfreeze_remove_home)
        } else entries
        val extra = buildList<Pair<String, () -> Unit>> {
            row.application?.let(battery::actionFor)?.let { operation ->
                add(getString(operation.title) to { battery.apply(operation) })
            }
            if (showStatus) add(getString(R.string.package_status_controls) to { showPackageStatus(pkg) })
            if (row.firewallBlocked || row.firewallPending)
                add(getString(R.string.action_disable_firewall) to { disableFirewall(pkg) })
        }
        val menu = extra.map { it.first } + visibleEntries
        PrivateDialogBuilder(activity).setTitle(row.label).setItems(menu.toTypedArray()) { _, index ->
            if (index < extra.size) {
                extra[index].second()
                return@setItems
            }
            when (visibleEntries[index - extra.size]) {
                getString(R.string.action_launch) -> launchApp(pkg)
                action -> setListFrozen(!frozen, listOf(info))
                getString(R.string.action_deferred_task) -> {
                    val values = resources.getIntArray(R.array.deferred_task_values)
                    val entries = arrayOfNulls<String>(values.size)
                    values.forEachIndexed { i, it ->
                        entries[i] = resources.getQuantityString(R.plurals.deferred_task_entry, it, it)
                    }
                    PrivateDialogBuilder(activity).setTitle(R.string.action_deferred_task)
                        .setItems(entries) schedule@{ _, i ->
                            if (!HWork.setDeferredFrozen(pkg, !frozen, values[i].toLong())) {
                                HUI.showToast(R.string.operation_failed, getString(R.string.action_deferred_task))
                                return@schedule
                            }
                            Snackbar.make(
                                activity.fab, resources.getQuantityString(
                                    R.plurals.msg_deferred_task, values[i], values[i], action, info.name
                                ), Snackbar.LENGTH_INDEFINITE
                            ).setAction(R.string.action_undo) { HWork.cancelWork(pkg) }.show()
                        }.setNegativeButton(android.R.string.cancel, null).show()
                }

                getString(if (info.pinned) R.string.action_unpin else R.string.action_pin) -> {
                    info.pinned = !info.pinned
                    HailData.saveApps()
                    updateCurrentList()
                }

                getString(if (info.whitelisted) R.string.action_remove_whitelist else R.string.action_whitelist) -> {
                    info.whitelisted = !info.whitelisted
                    HailData.saveApps()
                    updateCurrentList()
                }

                getString(R.string.action_tag_set) -> tagDialog(info)

                getString(R.string.action_add_pin_shortcut) -> tabs?.takeIf { it.tabCount > 1 }?.let {
                    PrivateDialogBuilder(requireActivity()).setTitle(R.string.action_unfreeze_tag)
                        .setItems(HailData.tags.map { it.first }.toTypedArray()) { _, index ->
                            HShortcuts.addPinShortcut(
                                info,
                                pkg,
                                info.name,
                                HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg).addTag(HailData.tags[index].first)
                            )
                        }.setPositiveButton(R.string.action_skip) { _, _ ->
                            HShortcuts.addPinShortcut(
                                info, pkg, info.name, HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg)
                            )
                        }.setNegativeButton(android.R.string.cancel, null).show()
                } ?: HShortcuts.addPinShortcut(
                    info, pkg, info.name, HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg)
                )

                getString(R.string.action_export_clipboard) -> exportToClipboard(listOf(info))
                getString(R.string.action_remove_home) -> removeCheckedApp(pkg)
                getString(R.string.action_unfreeze_remove_home) -> setListFrozen(false, listOf(info), removeAfter = true)
                else -> Unit
            }
        }.setNeutralButton(R.string.action_details) { _, _ ->
            HUI.startActivity(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, HPackages.packageUri(pkg)
            )
        }.setNegativeButton(android.R.string.cancel, null).show()
        return true
    }

    private fun disableFirewall(pkg: String) {
        val origin = binding
        operations++
        activity.lifecycleScope.launch {
            try {
                val error = FreezeFirewall.disableExplicitly(app, pkg)
                if (_binding === origin) {
                    origin.root.showActionFeedback(error)
                    if (error == null) Snackbar.make(origin.root, R.string.firewall_disabled_for_app, Snackbar.LENGTH_SHORT).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_binding === origin) origin.root.showActionFeedback(e.message ?: getString(R.string.freeze_firewall_unverified))
            } finally {
                operations--
                if (_binding === origin) updateCurrentList()
            }
        }
    }

    private fun showPackageStatus(pkg: String, message: String? = null) {
        PackageStatusDialog.show(childFragmentManager, pkg, message)
    }

    private fun tagDialog(info: AppInfo) {
        val checkedItems = BooleanArray(HailData.tags.size) { index ->
            HailData.tags[index].second in info.tagIdList
        }
        PrivateDialogBuilder(activity).setTitle(R.string.action_tag_set).setMultiChoiceItems(
            HailData.tags.map { it.first }.toTypedArray(), checkedItems
        ) { _, index, isChecked ->
            checkedItems[index] = isChecked
        }.setPositiveButton(android.R.string.ok) { _, _ ->
            info.tagIdList.clear()
            checkedItems.forEachIndexed { index, checked ->
                if (checked) info.tagIdList.add(HailData.tags[index].second)
            }
            if (info.tagIdList.isEmpty()) {
                removeCheckedApp(info.packageName, false)
            }
            HailData.saveApps()
            updateCurrentList()
        }.setNeutralButton(R.string.action_tag_add) { _, _ ->
            showTagDialog(listOf(info))
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun deselect(update: Boolean = true) {
        selectedList.clear()
        if (!update) return
        updateCurrentList()
        updateBarTitle()
    }

    private fun reviewBatterySelection() {
        val owner = _binding ?: return
        val reviewed = selectedList.mapTo(linkedSetOf()) { it.packageName }
        battery.review(reviewed) {
            if (_binding === owner && multiselect &&
                selectedList.mapTo(hashSetOf()) { it.packageName } == reviewed) deselect()
        }
    }

    private fun onMultiSelect() {
        val actions = listOfNotNull(
            R.string.action_freeze,
            R.string.action_unfreeze,
            R.string.rog_app_battery_menu.takeIf { battery.supported },
            R.string.action_tag_set,
            R.string.action_export_clipboard,
            R.string.action_remove_home,
            R.string.action_unfreeze_remove_home
        )
        PrivateDialogBuilder(activity).setTitle(getString(R.string.msg_selected, selectedList.size.toString()))
            .setItems(actions.map { getString(it) }.toTypedArray()) { _, which ->
            when (actions[which]) {
                R.string.action_freeze -> {
                    setListFrozen(true, selectedList)
                    deselect()
                }

                R.string.action_unfreeze -> {
                    setListFrozen(false, selectedList)
                    deselect()
                }

                R.string.rog_app_battery_menu -> reviewBatterySelection()

                R.string.action_tag_set -> triStateTagDialog()

                R.string.action_export_clipboard -> {
                    exportToClipboard(selectedList)
                    deselect()
                }

                R.string.action_remove_home -> {
                    selectedList.forEach { removeCheckedApp(it.packageName, false) }
                    HailData.saveApps()
                    deselect()
                }

                R.string.action_unfreeze_remove_home -> {
                    setListFrozen(false, selectedList, removeAfter = true)
                    deselect()
                }
            }
        }.setNegativeButton(R.string.action_deselect) { _, _ ->
            deselect()
        }.setNeutralButton(R.string.action_select_all) { _, _ ->
            if (!resultsReady()) return@setNeutralButton
            selectedList.addAll(pagerAdapter.apps.filterNot { it in selectedList })
            updateCurrentList()
            updateBarTitle()
            onMultiSelect()
        }.show()
    }

    private fun triStateTagDialog() {
        val initialStates = Array(HailData.tags.size) { index ->
            val tagId = HailData.tags[index].second
            when (selectedList.count { tagId in it.tagIdList }) {
                selectedList.size -> ToggleableState.On
                0 -> ToggleableState.Off
                else -> ToggleableState.Indeterminate
            }
        }
        val states = mutableStateListOf(*initialStates)
        PrivateDialogBuilder(activity).setTitle(R.string.action_tag_set).setView(ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { AppTheme { TriStateTagList(initialStates, states) } }
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            selectedList.forEach {
                states.forEachIndexed { index, state ->
                    val tagId = HailData.tags[index].second
                    when (state) {
                        ToggleableState.On -> {
                            if (tagId !in it.tagIdList) it.tagIdList.add(tagId)
                        }

                        ToggleableState.Off -> it.tagIdList.remove(tagId)
                        ToggleableState.Indeterminate -> {}
                    }
                }
                if (it.tagIdList.isEmpty()) removeCheckedApp(it.packageName, false)
            }
            HailData.saveApps()
            deselect()
        }.setNeutralButton(R.string.action_tag_add) { _, _ ->
            showTagDialog(selectedList)
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    @Composable
    private fun TriStateTagList(initialStates: Array<ToggleableState>, states: MutableList<ToggleableState>) = Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        HailData.tags.forEachIndexed { index, tag ->
            Row(modifier = Modifier.fillMaxWidth().clickable {
                states[index] = if (initialStates[index] == ToggleableState.Indeterminate) when (states[index]) {
                    ToggleableState.On -> ToggleableState.Off
                    ToggleableState.Off -> ToggleableState.Indeterminate
                    ToggleableState.Indeterminate -> ToggleableState.On
                }
                else if (states[index] == ToggleableState.On) ToggleableState.Off
                else ToggleableState.On
            }.padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TriStateCheckbox(
                    state = states[index],
                    onClick = null,
                    colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.secondary)
                )
                Spacer(modifier = Modifier.width(24.dp))
                Text(
                    text = tag.first,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }
    }

    private fun launchApp(packageName: String) {
        if (!launchingPackages.add(packageName)) return
        pagerAdapter.setPendingPackages(activity.homeActions.state.value.pendingPackages + launchingPackages)
        val mode = HailData.workingMode
        val trace = DecisionLog.begin("home", "launch", mode, packageName)
        binding.root.showActionFeedback(null)
        viewLifecycleOwner.lifecycleScope.launch {
            var dispatched = false
            var observationScheduled = false
            var recoveryRequested = false
            var changed = 0
            var prerequisiteFailures = 0
            var outcome = "NOT_DISPATCHED"
            try {
                val target = AppManager.prepareLaunch(packageName, mode, trace,
                    onUnfreezeResult = { result ->
                        changed += result.changed.size
                        prerequisiteFailures += result.failed.size + result.missing.size + result.firewallFailures.size
                    }, onRecoveryRequested = { recoveryRequested = true })
                if (!isResumed) {
                    trace?.skipped(packageName, "Home is no longer in the foreground")
                    return@launch
                }
                if (target != null) {
                    val fence = LaunchDiagnostics.beforeDispatch()
                    startActivity(target)
                    dispatched = true
                    if (recoveryRequested) app.observeNativeRebootRecovery(packageName)
                    else app.recordLaunch(packageName)
                    LaunchDiagnostics.dispatched(packageName, trace, fence, recoveryRequested, prerequisiteFailures)
                    observationScheduled = true
                }
            } catch (e: CancellationException) {
                outcome = "CANCELLED_UNKNOWN"
                app.recheckSavedProtection()
                throw e
            } catch (e: FreezeActionException) {
                outcome = "DISPATCH_FAILED"
                trace?.error("unfreeze_request_failed", packageName, e)
            } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
                outcome = "DISPATCH_FAILED"
                trace?.event("launch_unavailable", packageName, "reason" to "No current-user installation evidence")
                _binding?.root?.showActionFeedback(getString(R.string.unavailable_app_inline))
            } catch (e: RuntimeException) {
                outcome = "DISPATCH_FAILED"
                trace?.error("launch_failed", packageName, e)
                _binding?.root?.showActionFeedback(e.localizedMessage ?: getString(R.string.activity_not_found))
            } finally {
                if (!observationScheduled) trace?.complete(
                    if (outcome == "CANCELLED_UNKNOWN") outcome else if (changed > 0 || dispatched) "PARTIAL" else outcome,
                    "launchOutcome" to if (dispatched) {
                        if (recoveryRequested) "RECOVERY_DISPATCHED" else "DISPATCHED"
                    } else outcome,
                    "dispatched" to dispatched, "foregroundConfirmed" to false,
                    "changed" to changed, "prerequisiteFailures" to prerequisiteFailures,
                    "reconciliationRequired" to (outcome == "CANCELLED_UNKNOWN"), "rollbackVerified" to false)
                launchingPackages.remove(packageName)
                if (_binding != null) pagerAdapter.setPendingPackages(
                    activity.homeActions.state.value.pendingPackages + launchingPackages)
            }
        }
    }

    private fun setListFrozen(
        frozen: Boolean, list: List<AppInfo> = HailData.checkedList, removeAfter: Boolean = false,
        skipWhitelisted: Boolean = false, source: String = "home_selection"
    ) {
        val mode = HailData.workingMode
        val trace = DecisionLog.change(source, frozen, mode, list.singleOrNull()?.packageName)
        val targets = list.map { it.packageName to (skipWhitelisted && it.whitelisted) }
        val packages = targets.filterNot { it.second }.map { it.first }
        binding.root.showActionFeedback(null)
        if (mode == HailData.MODE_DEFAULT) {
            targets.filter { it.second }.forEach { trace?.skipped(it.first, "Whitelisted for this action") }
            trace?.skipped(packages.singleOrNull(), "Idle mode requires package controls or Android Settings")
            if (frozen) FreezeFeedback.showSkipped()
            return
        }
        val host = activity
        val request = HomeActionGate.Request(packages.toSet(), frozen, mode, HPackages.myUserId, removeAfter)
        val job = host.homeActions.launch(host.lifecycleScope, request) {
            targets.filter { it.second }.forEach { trace?.skipped(it.first, "Whitelisted for this action") }
            try {
                if (mode == HailData.MODE_SHIZUKU_HIDE && withContext(Dispatchers.IO) {
                    runCatching { !HShizuku.isRoot }.getOrDefault(false)
                }) {
                    trace?.skipped(null, "ADB-backed Shizuku cannot hide packages")
                    if (frozen) FreezeFeedback.showFailure()
                    return@launch
                }
                val result = AppManager.changeFrozen(packages, frozen, includeLabel = false, mode = mode, source = source, trace = trace)
                if (removeAfter) {
                    val removable = packages.filter { result.reachedTarget(it, frozen) }
                    if (removable.isNotEmpty()) {
                        removable.forEach { HailData.removeCheckedApp(it, false) }
                        HailData.saveApps()
                    }
                }
                if (frozen) FreezeFeedback.show(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace?.error("action_failed", packages.singleOrNull(), e)
                if (frozen) FreezeFeedback.showFailure()
            }
        }
        if (job == null) trace?.event("action_joined", null, "packages" to packages.distinct().size,
            "reason" to "Identical Home action is already in flight")
        pagerAdapter.setPendingPackages(host.homeActions.state.value.pendingPackages + launchingPackages)
        updateActionControls()
    }

    private fun showBulkPreview() {
        // Optional and informational. This never queues a mutation, asks for confirmation or
        // supplies authorization data to the actual action.
        val targets = (if (multiselect) selectedList.toList() else currentApps()).toList()
        val skipWhitelist = !multiselect
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val snapshot = AppMetadataRepository.snapshot()
                val summary = withContext(Dispatchers.Default) {
                    val uidCounts = snapshot.entries.values.filter { it.record.installed }
                        .groupingBy { it.info.uid }.eachCount()
                    BulkFreezePreview.summarize(targets.map { info ->
                        val entry = snapshot.entries[info.packageName]
                        BulkFreezePreview.Target(info.packageName, when {
                            entry == null || entry.state.unavailable -> BulkFreezePreview.State.ABSENT
                            entry.state == AppInfo.State.FROZEN -> BulkFreezePreview.State.ALREADY_FROZEN
                            else -> BulkFreezePreview.State.READY
                        }, entry?.info?.uid, info.packageName == app.packageName || (skipWhitelist && info.whitelisted))
                    }, uidCounts)
                }
                (parentFragment as? HomeFragment)?.showBulkPreview(getString(R.string.home_bulk_preview_summary,
                    summary.ready, summary.settled, summary.absent, summary.excluded, summary.sharedUid))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                HLog.e(error)
                _binding?.root?.showActionFeedback(getString(R.string.apps_load_failed))
            }
        }
    }

    private fun showTagDialog(list: List<AppInfo>? = null) {
        val tabLayout = tabs ?: return  // The view has been destroyed; return directly.
        val homeAdapter = adapter ?: return

        val binding = DialogInputBinding.inflate(layoutInflater)
        binding.inputLayout.setHint(R.string.tag)
        list ?: binding.editText.setText(tag?.first ?: "")
        PrivateDialogBuilder(activity).setTitle(if (list != null) R.string.action_tag_add else R.string.action_tag_set)
            .setView(binding.root).setPositiveButton(android.R.string.ok) { _, _ ->
                val tagName = binding.editText.text.toString().trim()
                if (tagName.isEmpty()) return@setPositiveButton
                if (HailData.tags.any { it.first == tagName }) return@setPositiveButton
                if (list != null) { // Add tag
                    val tagId = HomeLibrary.freshTagId(tagName, HailData.tags.mapTo(hashSetOf()) { it.second })
                    HailData.tags.add(tagName to tagId)
                    homeAdapter.notifyItemInserted(homeAdapter.itemCount - 1)
                    if (query.isEmpty() && tabLayout.tabCount == 2) tabLayout.isVisible = true
                    if (list == selectedList) triStateTagDialog() else tagDialog(list.first())
                } else { // Rename tag
                    val position = tabLayout.selectedTabPosition
                    if (position !in HailData.tags.indices) return@setPositiveButton
                    // The retained page and managed apps both refer to this stable ID.
                    HailData.tags[position] = tagName to HailData.tags[position].second
                    homeAdapter.notifyItemChanged(position)
                }
                HailData.saveTags()
            }.apply {
                val position = tabLayout.selectedTabPosition
                if (list != null || position <= 0 || position !in HailData.tags.indices) return@apply
                setNeutralButton(R.string.action_tag_remove) { _, _ ->
                    val tagIdToRemove = HailData.tags[position].second
                    HailData.checkedList.toList().forEach {
                        if (it.tagIdList.remove(tagIdToRemove) && it.tagIdList.isEmpty()) {
                            removeCheckedApp(it.packageName, false)
                        }
                    }
                    HailData.tags.removeAt(position)
                    homeAdapter.notifyItemRemoved(position)
                    if (tabLayout.tabCount == 1) tabLayout.isVisible = false
                    HailData.saveTags()
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun exportToClipboard(list: List<AppInfo>) {
        if (list.isEmpty()) return
        HUI.copyText(if (list.size > 1) JSONArray().run {
            list.forEach { put(it.packageName) }
            toString()
        } else list[0].packageName)
    }

    private fun importFromClipboard() = viewLifecycleOwner.lifecycleScope.launch {
        val tagId = tag?.second ?: return@launch
        try {
            val text = requireNotNull(HUI.pasteText())
            val installed = withContext(Dispatchers.IO) {
                require(text.length <= 1_048_576)
                val start = text.indexOf('[')
                val values = if (start < 0) listOf(text) else {
                    val array = JSONArray(text.substring(start..text.lastIndexOf(']')))
                    List(array.length()) { array.get(it) }
                }
                HomeLibrary.packages(values).filter {
                    ensureActive()
                    HPackages.getApplicationInfoOrNull(it) != null
                }
            }
            if (tag?.second != tagId) return@launch
            val added = installed.filterNot(HailData::isChecked)
            if (added.isNotEmpty()) {
                added.forEach { HailData.addCheckedApp(it, tagId, false) }
                HailData.saveApps()
                updateCurrentList()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // JSON errors may quote the user's clipboard. Do not copy them into a toast or log.
            _binding?.root?.showActionFeedback(getString(R.string.operation_failed,
                getString(R.string.action_import_clipboard)))
        }
    }

    private suspend fun importFrozenApp(): Int {
        val tagId = tag?.second ?: return 0
        val mode = HailData.workingMode
        val packages = withContext(Dispatchers.IO) {
            PackageLookup(mode).all().filterValues { AppManager.state(it, mode) == AppInfo.State.FROZEN }.keys
        }
        if (tag?.second != tagId || mode != HailData.workingMode) return 0
        val added = packages.filterNot(HailData::isChecked)
        added.forEach { HailData.addCheckedApp(it, tagId, false) }
        return added.size
    }

    private fun removeCheckedApp(packageName: String, saveApps: Boolean = true) {
        HailData.removeCheckedApp(packageName, saveApps)
        if (saveApps) updateCurrentList()
    }

    private fun MenuItem.updateIcon() = icon?.setTint(
        MaterialColors.getColor(
            activity.findViewById(R.id.toolbar),
            if (multiselect) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface
        )
    )

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        if ((item.itemId == R.id.action_freeze_current || item.itemId == R.id.action_unfreeze_current ||
                item.itemId == R.id.action_export_current || (item.itemId == R.id.action_bulk_preview && !multiselect))
            && !resultsReady()) return true
        when (item.itemId) {
            R.id.action_selected_battery -> {
                reviewBatterySelection()
                return true
            }

            R.id.action_multiselect -> {
                multiselect = !multiselect
                item.updateIcon()
                if (multiselect) {
                    updateBarTitle()
                } else deselect()
            }

            R.id.action_freeze_current -> setListFrozen(true, currentApps(), skipWhitelisted = true, source = "home_current")
            R.id.action_bulk_preview -> showBulkPreview()

            R.id.action_unfreeze_current -> setListFrozen(false, currentApps(), source = "home_current")
            R.id.action_freeze_all -> setListFrozen(true, source = "home_all")
            R.id.action_unfreeze_all -> setListFrozen(false, source = "home_all")
            R.id.action_freeze_non_whitelisted -> setListFrozen(true, skipWhitelisted = true, source = "home_non_whitelisted")

            R.id.action_import_clipboard -> importFromClipboard()
            R.id.action_import_frozen -> viewLifecycleOwner.lifecycleScope.launch {
                try {
                    if (importFrozenApp() > 0) {
                        HailData.saveApps()
                        updateCurrentList()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    HLog.e(error)
                    _binding?.root?.showActionFeedback(getString(R.string.apps_load_failed))
                }
            }

            R.id.action_export_current -> exportToClipboard(currentApps())
            R.id.action_export_all -> exportToClipboard(HailData.checkedList)
            else -> return false
        }
        return true
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_home, menu)
        val searchView = menu.findItem(R.id.action_search).actionView as SearchView
        if (HailData.nineKeySearch) {
            val editText = searchView.findViewById<EditText>(androidx.appcompat.R.id.search_src_text)
            editText.inputType = InputType.TYPE_CLASS_PHONE
        }
        if (requestedQuery.isNotEmpty()) {
            menu.findItem(R.id.action_search).expandActionView()
            searchView.setQuery(requestedQuery, false)
            searchView.clearFocus()
        }
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String): Boolean {
                postQuery(newText)
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                postQuery(query, immediate = true)
                return true
            }
        })
        menu.findItem(R.id.action_multiselect).updateIcon()
        batteryMenu = menu.findItem(R.id.action_selected_battery)
        updateBatteryMenu()
    }

    override fun onPause() {
        (getActivity() as? MainActivity)?.fab?.removeCallbacks(revealFreeze)
        super.onPause()
    }

    override fun onDestroyView() {
        batteryMenu = null
        submittedRows = emptyList()
        renderedQuery = null
        submittedQuery = null
        requestedQuery = ""
        query = ""
        launchingPackages.clear()
        queryJob?.cancel()
        listJob?.cancel()
        listJob = null
        baseRows = null
        (getActivity() as? MainActivity)?.takeIf { it.homeActionOwner === fabOwner }?.let { host ->
            host.homeActionOwner = null
            host.fab.setOnClickListener(null)
            host.fab.setOnLongClickListener(null)
            host.fab.isEnabled = true
        }
        binding.recyclerView.adapter = null
        super.onDestroyView()
        _binding = null
    }
}
