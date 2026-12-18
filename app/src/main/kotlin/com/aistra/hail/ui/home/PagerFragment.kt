package com.aistra.hail.ui.home

import android.os.Bundle
import com.aistra.hail.rog.RogDevice
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.rog.power.BatterySaverRuntime
import androidx.activity.result.contract.ActivityResultContracts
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
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private var query: String = String()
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
    private val activeOperations get() = operations + activity.homeActions.state.value.active
    private var multiselect: Boolean
        set(value) {
            (parentFragment as HomeFragment).multiselect = value
        }
        get() = (parentFragment as HomeFragment).multiselect
    private val selectedList get() = (parentFragment as HomeFragment).selectedList
    private val tabs: TabLayout? get() = (parentFragment as? HomeFragment)?.binding?.tabs
    private val adapter: HomeAdapter? get() = (parentFragment as? HomeFragment)?.binding?.pager?.adapter as? HomeAdapter
    private val tag: Pair<String, Int>? get() = tabs?.let { HailData.tags.getOrNull(it.selectedTabPosition) }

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
                    when (newState) {
                        RecyclerView.SCROLL_STATE_IDLE -> activity.fab.run {
                            postDelayed({ if (tag != null) show() }, 1000)
                        }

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
        activity.fab.setOnClickListener {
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
            val restrictedApps = RogPowerControls.restrictedApps(force = request.origins.any {
                it == "resume" || it == "pull_refresh" || it == "rog_power_session"
            })
            val managedApps = BatterySaverRuntime.state.value.apps.filter { it.enabled }.associateBy { it.pkg }
            val rows = withContext(Dispatchers.Default) {
                ordered.mapNotNull { row ->
                    ensureActive()
                    val pkg = row.info.packageName
                    val index = source.entries[pkg]?.search ?: AppSearchIndex(pkg, row.label)
                    if (!index.matches(search)) return@mapNotNull null
                    val target = protection?.target(AppKey.of(HPackages.myUserId, pkg))
                    row.copy(batteryRestricted = restrictedApps?.contains(pkg) == true, batteryManaged = pkg in managedApps,
                        batteryPaused = (managedApps[pkg]?.exemptUntil ?: 0L) > 0L, firewallBlocked = target?.verified == true,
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
            binding.empty.isVisible = rows.isEmpty()
            val renderedBinding = binding
            val renderedAdapter = pagerAdapter
            showSelection(rows) {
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
            _binding?.refresh?.isRefreshing = activeOperations > 0
            return false
        }
    }

    private fun postQuery(text: String, immediate: Boolean = false) {
        queryJob?.cancel()
        queryJob = viewLifecycleOwner.lifecycleScope.launch {
            if (!immediate && text.isNotEmpty()) delay(150)
            if (query == text) return@launch
            query = text
            tabs?.run { isVisible = query.isEmpty() && tabCount > 1 }
            updateCurrentList(refreshMetadata = false, origin = "search")
        }
    }

    private fun showSelection(rows: List<HomeRow> = pagerAdapter.currentList, onCommitted: (() -> Unit)? = null) {
        val selected = selectedList.toHashSet()
        pagerAdapter.submitList(rows.map { row ->
            val isSelected = row.info in selected
            if (row.selected == isSelected) row else row.copy(selected = isSelected)
        }) { onCommitted?.invoke() }
    }

    private fun currentApps(): List<AppInfo> {
        if (query.isNotEmpty()) return pagerAdapter.apps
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

    private fun updateBarTitle() {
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
        val extra = listOfNotNull(
            if (showStatus) getString(R.string.package_status_controls) else null,
            if (row.firewallBlocked || row.firewallPending) getString(R.string.action_disable_firewall) else null,
            if (RogDevice.isAsus) getString(R.string.rog_app_battery_menu) else null
        )
        val menu = extra + entries
        PrivateDialogBuilder(activity).setTitle(row.label).setItems(menu.toTypedArray()) { _, index ->
            if (index < extra.size) {
                if (extra[index] == getString(R.string.action_disable_firewall)) disableFirewall(pkg)
                else if (extra[index] == getString(R.string.rog_app_battery_menu)) showAppBatteryControls(row)
                else showPackageStatus(pkg)
                return@setItems
            }
            when (index - extra.size) {
                0 -> launchApp(pkg)
                1 -> setListFrozen(!frozen, listOf(info))
                2 -> {
                    val values = resources.getIntArray(R.array.deferred_task_values)
                    val entries = arrayOfNulls<String>(values.size)
                    values.forEachIndexed { i, it ->
                        entries[i] = resources.getQuantityString(R.plurals.deferred_task_entry, it, it)
                    }
                    PrivateDialogBuilder(activity).setTitle(R.string.action_deferred_task)
                        .setItems(entries) { _, i ->
                            HWork.setDeferredFrozen(pkg, !frozen, values[i].toLong())
                            Snackbar.make(
                                activity.fab, resources.getQuantityString(
                                    R.plurals.msg_deferred_task, values[i], values[i], action, info.name
                                ), Snackbar.LENGTH_INDEFINITE
                            ).setAction(R.string.action_undo) { HWork.cancelWork(pkg) }.show()
                        }.setNegativeButton(android.R.string.cancel, null).show()
                }

                3 -> {
                    info.pinned = !info.pinned
                    HailData.saveApps()
                    updateCurrentList()
                }

                4 -> {
                    info.whitelisted = !info.whitelisted
                    HailData.saveApps()
                    updateCurrentList()
                }

                5 -> tagDialog(info)

                6 -> tabs?.takeIf { it.tabCount > 1 }?.let {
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

                7 -> exportToClipboard(listOf(info))
                8 -> removeCheckedApp(pkg)
                9 -> setListFrozen(false, listOf(info), removeAfter = true)
            }
        }.setNeutralButton(R.string.action_details) { _, _ ->
            HUI.startActivity(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, HPackages.packageUri(pkg)
            )
        }.setNegativeButton(android.R.string.cancel, null).show()
        return true
    }

    private fun showAppBatteryControls(row: HomeRow) {
        val pkg = row.info.packageName
        val canWrite = RogPowerControls.available && row.application?.let { BatterySaverRuntime.eligible(requireContext(), it) } == true
        val native = "Open native app battery settings"
        val toggle = if (row.batteryManaged) "Remove Hail Battery Saver" else "Enable Hail Battery Saver"
        val evidence = "Copy current app battery diagnostics"
        val options = listOf(native) + (if (RogPowerControls.available) listOf(evidence) else emptyList()) +
            (if (canWrite || row.batteryManaged) listOf(toggle) else emptyList())
        PrivateDialogBuilder(activity).setTitle("Battery controls · ${row.label}")
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    native -> HUI.startActivity(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, HPackages.packageUri(pkg))
                    evidence -> {
                        val appContext = requireContext().applicationContext
                        viewLifecycleOwner.lifecycleScope.launch {
                            try {
                                val report = withContext(Dispatchers.IO) { RogPowerControls.appPowerEvidence(pkg) }
                                appContext.getSystemService(android.content.ClipboardManager::class.java)
                                    ?.setPrimaryClip(android.content.ClipData.newPlainText("App battery evidence", report))
                                _binding?.root?.showActionFeedback("App battery diagnostics copied")
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (error: Exception) { _binding?.root?.showActionFeedback(error.message ?: "Evidence unavailable") }
                        }
                    }
                    toggle -> {
                        val enable = !row.batteryManaged
                        PrivateDialogBuilder(activity).setTitle(toggle)
                            .setMessage(if (enable)
                                "Restrict background activity and request device-wide power saving while this app is open. Notifications and sync may be delayed."
                                else "Restore only restrictions owned by Hail.")
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                if (enable && Build.VERSION.SDK_INT >= 33 &&
                                    androidx.core.content.ContextCompat.checkSelfPermission(requireContext(), android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                    notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                }
                                val appContext = requireContext().applicationContext
                                viewLifecycleOwner.lifecycleScope.launch {
                                    try {
                                        BatterySaverRuntime.select(appContext, pkg, enable)
                                        _binding?.root?.showActionFeedback("Hail Battery Saver policy saved")
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (error: Exception) { _binding?.root?.showActionFeedback(error.message ?: "Battery policy unavailable") }
                                    finally {
                                        if (_binding != null) {
                                            RogPowerControls.restrictedApps(force = true)
                                            updateCurrentList(refreshMetadata = false, origin = "app_power")
                                        }
                                    }
                                }
                            }.setNegativeButton(android.R.string.cancel, null).show()
                    }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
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

    private fun onMultiSelect() {
        PrivateDialogBuilder(activity).setTitle(
            getString(
                R.string.msg_selected, selectedList.size.toString()
            )
        ).setItems(
            intArrayOf(
                R.string.action_freeze,
                R.string.action_unfreeze,
                R.string.action_tag_set,
                R.string.action_export_clipboard,
                R.string.action_remove_home,
                R.string.action_unfreeze_remove_home
            ).map { getString(it) }.toTypedArray()
        ) { _, which ->
            when (which) {
                0 -> {
                    setListFrozen(true, selectedList)
                    deselect()
                }

                1 -> {
                    setListFrozen(false, selectedList)
                    deselect()
                }

                2 -> triStateTagDialog()

                3 -> {
                    exportToClipboard(selectedList)
                    deselect()
                }

                4 -> {
                    selectedList.forEach { removeCheckedApp(it.packageName, false) }
                    HailData.saveApps()
                    deselect()
                }

                5 -> {
                    setListFrozen(false, selectedList, removeAfter = true)
                    deselect()
                }
            }
        }.setNegativeButton(R.string.action_deselect) { _, _ ->
            deselect()
        }.setNeutralButton(R.string.action_select_all) { _, _ ->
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
                    }, entry?.info?.uid, info.packageName == requireContext().packageName || (skipWhitelist && info.whitelisted))
                }, uidCounts)
            }
            (parentFragment as? HomeFragment)?.showBulkPreview(getString(R.string.home_bulk_preview_summary,
                summary.ready, summary.settled, summary.absent, summary.excluded, summary.sharedUid))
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
                val tagName = binding.editText.text.toString()
                val tagId = tagName.hashCode()
                if (HailData.tags.any { it.first == tagName || it.second == tagId }) return@setPositiveButton
                if (list != null) { // Add tag
                    HailData.tags.add(tagName to tagId)
                    homeAdapter.notifyItemInserted(homeAdapter.itemCount - 1)
                    if (query.isEmpty() && tabLayout.tabCount == 2) tabLayout.isVisible = true
                    if (list == selectedList) triStateTagDialog() else tagDialog(list.first())
                } else { // Rename tag
                    val position = tabLayout.selectedTabPosition
                    val defaultTab = position == 0
                    val oldTagId = HailData.tags[position].second
                    HailData.tags[position] = tagName to if (defaultTab) 0 else tagId
                    if (!defaultTab) {
                        HailData.checkedList.forEach {
                            val index = it.tagIdList.indexOf(oldTagId)
                            if (index != -1) it.tagIdList[index] = tagId
                        }
                    }
                    homeAdapter.notifyItemChanged(position)
                }
                HailData.saveTags()
            }.apply {
                val position = tabLayout.selectedTabPosition
                if (list != null || position == 0) return@apply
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

    private fun importFromClipboard() = runCatching {
        val str = HUI.pasteText() ?: throw IllegalArgumentException()
        val json = if (str.contains('[')) JSONArray(
            str.substring(
                str.indexOf('[')..str.indexOf(']', str.indexOf('['))
            )
        )
        else JSONArray().put(str)
        var i = 0
        for (index in 0 until json.length()) {
            val pkg = json.getString(index)
            if (HPackages.getApplicationInfoOrNull(pkg) != null && !HailData.isChecked(pkg)) {
                HailData.addCheckedApp(pkg, tag?.second ?: 0, false)
                i++
            }
        }
        if (i > 0) {
            HailData.saveApps()
            updateCurrentList()
        }
    }.onFailure { _binding?.root?.showActionFeedback(getString(R.string.operation_failed, it.localizedMessage ?: "Unknown")) }

    private suspend fun importFrozenApp(): Int {
        val tagId = tag?.second ?: 0
        val mode = HailData.workingMode
        val packages = withContext(Dispatchers.IO) {
            PackageLookup(mode).all().filterValues { AppManager.state(it, mode) == AppInfo.State.FROZEN }.keys
        }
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
        when (item.itemId) {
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
            R.id.action_import_frozen -> lifecycleScope.launch {
                val size = importFrozenApp()
                if (size > 0) {
                    HailData.saveApps()
                    updateCurrentList()
                }
            }

            R.id.action_export_current -> exportToClipboard(currentApps())
            R.id.action_export_all -> exportToClipboard(HailData.checkedList)
        }
        return false
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_home, menu)
        val searchView = menu.findItem(R.id.action_search).actionView as SearchView
        if (HailData.nineKeySearch) {
            val editText = searchView.findViewById<EditText>(androidx.appcompat.R.id.search_src_text)
            editText.inputType = InputType.TYPE_CLASS_PHONE
        }
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            private var inited = false
            override fun onQueryTextChange(newText: String): Boolean {
                if (inited) {
                    postQuery(newText)
                } else inited = true
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                postQuery(query, immediate = true)
                return true
            }
        })
        menu.findItem(R.id.action_multiselect).updateIcon()
    }

    override fun onDestroyView() {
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
