package com.aistra.hail.ui.apps

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.*
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.appcompat.widget.SearchView
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.fragment.app.viewModels
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.core.view.isVisible
import com.aistra.hail.ui.reveal
import androidx.recyclerview.widget.GridLayoutManager
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.AppMetadataRepository
import com.aistra.hail.app.AppRiskFilter
import com.aistra.hail.app.HailData
import com.aistra.hail.databinding.FragmentAppsBinding
import com.aistra.hail.firewall.trackers.TrackerScanner
import com.aistra.hail.firewall.trackers.ui.TrackerDetailsDialog
import com.aistra.hail.firewall.trackers.ui.TrackerDisplaySettings
import com.aistra.hail.firewall.trackers.ui.TrackerFilter
import com.aistra.hail.firewall.repo.FirewallStateRepository
import com.aistra.hail.firewall.ui.ProtectionDetailsDialog
import com.aistra.hail.firewall.ui.ProtectionPresentation
import com.aistra.hail.firewall.utils.ProtectionSnapshots
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.extensions.*
import com.aistra.hail.rog.power.BatterySaverRuntime
import com.aistra.hail.ui.BatterySaverActions
import com.aistra.hail.ui.home.PackageStatusDialog
import com.aistra.hail.ui.main.MainFragment
import com.aistra.hail.ui.showActionFeedback
import com.aistra.hail.ui.FreezeFeedback
import com.aistra.hail.utils.DecisionLog
import com.aistra.hail.utils.AppRisks
import com.aistra.hail.utils.HFiles
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.HPolicy
import com.aistra.hail.utils.HUI
import com.aistra.hail.views.HRecyclerView
import com.aistra.hail.ui.PrivateDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream

class AppsFragment : MainFragment(), AppsAdapter.OnItemClickListener, AppsAdapter.OnItemCheckedChangeListener,
    MenuProvider {

    private val model: AppsViewModel by viewModels()
    private val battery = BatterySaverActions(this)

    private var _binding: FragmentAppsBinding? = null
    private val binding get() = _binding!!
    private lateinit var appsAdapter: AppsAdapter
    private val sortOptions = listOf(
        HailData.SORT_NAME to R.string.sort_name,
        HailData.SORT_RISK_RECOMMENDED to R.string.app_sort_risk_recommended,
        HailData.SORT_RISK_UNSAFE to R.string.app_sort_risk_unsafe,
        HailData.SORT_INSTALL to R.string.sort_install,
        HailData.SORT_UPDATE to R.string.sort_update,
        HailData.SORT_TRACKERS to R.string.app_tracker_sort_count
    )

    private var contextApp: ApplicationInfo? = null
    private var contextTargetDisabled = false


    private var expanded = false
    private var exportApkPkg: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        exportApkPkg = savedInstanceState?.getString("pending-apk")
        expanded = savedInstanceState?.getBoolean("expanded-options") == true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pending-apk", exportApkPkg)
        outState.putBoolean("expanded-options", expanded)
        super.onSaveInstanceState(outState)
    }

    private val exportApk =
        registerForActivityResult(CreateDocument("application/vnd.android.package-archive")) { uri ->
            val exportApkPkg = exportApkPkg
            this.exportApkPkg = null
            if (exportApkPkg == null || uri == null) return@registerForActivityResult
            lifecycleScope.launch {
                _binding?.root?.showActionFeedback(null)
                runCatching {
                    withContext(Dispatchers.IO) {
                        val applicationInfo = requireNotNull(HPackages.getApplicationInfoOrNull(exportApkPkg)) {
                            app.getString(R.string.app_not_installed)
                        }
                        FileInputStream(applicationInfo.sourceDir).use { source ->
                            app.contentResolver.openOutputStream(uri, "rwt").use { target ->
                                HFiles.copy(source, requireNotNull(target) { "Could not open the selected document" })
                            }
                        }
                    }
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    _binding?.root?.showActionFeedback(getString(R.string.operation_failed, it.localizedMessage ?: "Unknown"))
                }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        _binding = FragmentAppsBinding.inflate(inflater, container, false)
        appsAdapter = AppsAdapter().apply {
            onItemClickListener = this@AppsFragment
            onItemCheckedChangeListener = this@AppsFragment
            onTrackerClick = ::showPrivacyDetails
            if (android.os.Build.VERSION.SDK_INT >= 30) onProtectionClick = { row ->
                ProtectionDetailsDialog.show(requireContext(), viewLifecycleOwner,
                    AppKey.of(HPackages.myUserId, row.info.packageName), row.label) {
                    PackageStatusDialog.show(childFragmentManager, row.info.packageName, source = "apps_status")
                }
            }
        }
        binding.refresh.apply {
            setOnRefreshListener { model.updateAppList(forceRefresh = true) }
            applyDefaultInsetter { marginRelative(isRtl, start = !isLandscape, end = true) }
        }
        binding.recyclerView.apply {
            activity.appbar.setLiftOnScrollTargetView(this)
            layoutManager = GridLayoutManager(activity, resources.getInteger(R.integer.apps_span))
            adapter = appsAdapter
            applyDefaultInsetter { paddingRelative(isRtl, bottom = isLandscape) }
            registerForContextMenu(this)
        }
        configureSortControls()
        configureRiskFilterControls()
        configurePrivacyControls()

        binding.appsOptionsPanel.isVisible = expanded
        renderOptions()
        binding.appsOptions.setOnClickListener {
            expanded = !expanded
            renderOptions()
            binding.appsOptionsPanel.reveal(expanded)
        }
        binding.appsEmpty.setOnClickListener { resetFilters() }
        model.message.observe(viewLifecycleOwner) { message ->
            if (message != null) {
                binding.root.showActionFeedback(getString(message))
                model.message.value = null
            }
        }
        model.isRefreshing.observe(viewLifecycleOwner) { refreshing ->
            binding.refresh.isRefreshing = refreshing
            if (refreshing) binding.appsEmpty.isVisible = false
        }
        model.displayApps.observe(viewLifecycleOwner) { rows ->
            val owner = binding
            appsAdapter.submitList(rows) {
                if (_binding !== owner) return@submitList
                owner.appsPrivacyCount.text = getString(R.string.app_tracker_visible_count, rows.size,
                    rows.count { (it.trackerResult as? TrackerScanner.ScanResult.Success)?.complete == true })
                owner.appsEmpty.isVisible = rows.isEmpty()
                renderOptions()
            }
        }
        childFragmentManager.setFragmentResultListener(PackageStatusDialog.RESULT, viewLifecycleOwner) { _, result ->
            result.getString(PackageStatusDialog.REMOVE)?.let { HailData.removeCheckedApp(it) }
            updateAppList()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Mutation completion already invalidates metadata; a second collector cancels
                // the same refresh again and duplicates work during bulk package broadcasts.
                AppMetadataRepository.invalidations.collect { updateAppList() }
            }
        }
        if (battery.supported) viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                BatterySaverRuntime.state.collect { snapshot ->
                    appsAdapter.setBatteryPackages(snapshot.apps.asSequence()
                        .filter { it.enabled && it.exemptUntil == 0L }.map { it.pkg }.toSet())
                }
            }
        }
        binding.appsProtectionStatus.visibility = if (android.os.Build.VERSION.SDK_INT >= 30) View.VISIBLE else View.GONE
        if (android.os.Build.VERSION.SDK_INT >= 30) viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val repository = FirewallStateRepository(requireContext().applicationContext)
                try {
                    repository.state.collect {
                        val snapshot = ProtectionSnapshots.capture(requireContext())
                        appsAdapter.setProtectionSnapshot(snapshot)
                        ProtectionPresentation.bindSummary(binding.appsProtectionStatus, snapshot) {
                            ProtectionDetailsDialog.showSummary(requireContext(), viewLifecycleOwner)
                        }
                    }
                } finally { repository.close() }
            }
        }
        return binding.root
    }

    private fun renderOptions() {
        val count = listOf(HailData.appRiskFilter != AppRiskFilter.ALL, model.trackerFilter != TrackerFilter.ALL,
            !HailData.filterFrozenApps || !HailData.filterUnfrozenApps, HailData.filterSystemApps).count { it }
        androidx.core.view.ViewCompat.setStateDescription(binding.appsOptions, getString(if (expanded)
            R.string.app_guidance_expanded else R.string.app_guidance_collapsed))
        binding.appsOptions.text = when {
            expanded -> getString(R.string.apps_hide_options)
            count > 0 -> getString(R.string.apps_options_active, count)
            else -> getString(R.string.apps_options)
        }
    }

    private fun resetFilters() {
        HailData.changeAppsFilter(HailData.FILTER_USER_APPS, true)
        HailData.changeAppsFilter(HailData.FILTER_SYSTEM_APPS, false)
        HailData.changeAppsFilter(HailData.FILTER_FROZEN_APPS, true)
        HailData.changeAppsFilter(HailData.FILTER_UNFROZEN_APPS, true)
        HailData.changeAppsRiskFilter(AppRiskFilter.ALL)
        model.setTrackerFilter(TrackerFilter.ALL)
        model.postQuery("", 0L)
        binding.appsPrivacyFilter.setSelection(TrackerFilter.ALL.ordinal, false)
        syncRiskFilterControl()
        requireActivity().invalidateOptionsMenu()
        updateDisplayAppList()
    }

    private fun visiblePackages(): List<String>? {
        val rows = model.visibleRows(appsAdapter.currentList)
        if (rows == null) binding.root.showActionFeedback(getString(R.string.apps_wait_for_results))
        return rows?.map { it.info.packageName }?.distinct()
    }

    private fun configureSortControls() {
        binding.appsSortControls.applyDefaultInsetter { marginRelative(isRtl, start = !isLandscape, end = true) }
        binding.appRiskHelp.applyDefaultInsetter { marginRelative(isRtl, start = !isLandscape, end = true) }
        binding.appsSort.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item,
            sortOptions.map { getString(it.second) }).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        syncSortControl()
        binding.appsSort.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val sort = sortOptions.getOrNull(position)?.first ?: return
                if (sort == HailData.sortBy) return
                HailData.changeAppsSort(sort)
                updateDisplayAppList()
                _binding?.recyclerView?.scrollToPosition(0)
                requireActivity().invalidateOptionsMenu()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        binding.appRiskInfo.setOnClickListener {
            it.isSelected = !it.isSelected
            binding.appRiskHelp.reveal(it.isSelected)
            if (it.isSelected) binding.appsOptionsPanel.post {
                _binding?.appsOptionsPanel?.fullScroll(View.FOCUS_DOWN)
            }
        }
        binding.appRiskSource.setOnClickListener {
            if (!HUI.openLink(AppRisks.SOURCE_URL)) {
                binding.root.showActionFeedback(getString(R.string.app_risk_source_unavailable))
            }
        }
    }

    private fun syncSortControl() {
        val position = sortOptions.indexOfFirst { it.first == HailData.sortBy }.coerceAtLeast(0)
        _binding?.appsSort?.let { if (it.selectedItemPosition != position) it.setSelection(position, false) }
    }

    private fun configureRiskFilterControls() {
        binding.appsRiskFilterControls.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        binding.appsRiskFilter.adapter = AppRiskFilterAdapter(requireContext())
        syncRiskFilterControl()
        binding.appsRiskFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val filter = AppRiskFilter.entries.getOrNull(position) ?: return
                if (filter == HailData.appRiskFilter) return
                HailData.changeAppsRiskFilter(filter)
                updateDisplayAppList()
                _binding?.recyclerView?.scrollToPosition(0)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun syncRiskFilterControl() {
        val position = AppRiskFilter.entries.indexOf(HailData.appRiskFilter)
        _binding?.appsRiskFilter?.let {
            if (it.selectedItemPosition != position) it.setSelection(position, false)
        }
    }

    private fun configurePrivacyControls() {
        binding.appsPrivacyFilterControls.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        binding.appsPrivacyCount.applyDefaultInsetter {
            marginRelative(isRtl, start = !isLandscape, end = true)
        }
        binding.appsPrivacyFilter.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item,
            TrackerFilter.entries.map { it.label(requireContext()) }).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.appsPrivacyFilter.setSelection(model.trackerFilter.ordinal, false)
        binding.appsPrivacyFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                TrackerFilter.entries.getOrNull(position)?.let(model::setTrackerFilter)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        binding.appsPrivacySettings.setOnClickListener { showPrivacySettings() }
    }

    private fun showPrivacySettings() {
        TrackerDisplaySettings.show(requireContext()) { model.updateDisplayAppList() }
    }

    private fun showPrivacyDetails(row: InstalledRow) {
        TrackerDetailsDialog.show(requireContext(), row.info.packageName, HPackages.myUserId, row.label,
            onFreeze = { addToHome(listOf(row.info.packageName)) },
            onFirewall = { activity.openTab(R.id.nav_firewall) }, owner = viewLifecycleOwner)
    }

    private fun selectFilteredApps() {
        // Capture the visible set once; scans or package updates cannot broaden an accepted selection.
        val packages = visiblePackages() ?: return
        if (packages.isEmpty()) {
            binding.root.showActionFeedback(getString(R.string.app_tracker_empty_selection))
            return
        }
        PrivateDialogBuilder(activity).setTitle(R.string.app_tracker_bulk_select)
            .setMessage(getString(R.string.app_tracker_bulk_review, packages.size))
            .setPositiveButton(R.string.app_tracker_add_home) { _, _ -> addToHome(packages) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun addToHome(packages: Collection<String>) {
        packages.forEach { HailData.addCheckedApp(it, saveApps = false) }
        HailData.saveApps()
        model.updateDisplayAppList()
        activity.openTab(R.id.nav_home)
    }

    override fun onItemClick(buttonView: CompoundButton) {
        buttonView.toggle()
    }

    override fun onCreateContextMenu(
        menu: ContextMenu, v: View, menuInfo: ContextMenu.ContextMenuInfo?
    ) {
        val holder = (menuInfo as? HRecyclerView.RecyclerViewContextMenuInfo)?.viewHolder as? AppsAdapter.ViewHolder ?: return
        val row = appsAdapter.currentList.getOrNull(holder.bindingAdapterPosition) ?: return
        val info = row.info
        contextApp = info
        contextTargetDisabled = if (HailData.workingMode.endsWith(HailData.DISABLE)) !row.frozen else info.enabled
        menu.setHeaderTitle(info.loadLabel(activity.packageManager))
        activity.menuInflater.inflate(R.menu.menu_apps_action, menu)
        if (row.installed) battery.actionFor(info)?.let { operation ->
            menu.findItem(R.id.action_app_battery).apply {
                isVisible = true
                setTitle(operation.title)
                setOnMenuItemClickListener {
                    battery.apply(operation)
                    true
                }
            }
        }
        if (HPackages.isSystemApp(info) && info.packageName != app.packageName) {
            menu.findItem(R.id.action_package_status).isVisible = true
            menu.findItem(R.id.action_system_enabled).apply {
                isVisible = row.installed
                setTitle(if (HailData.workingMode.endsWith(HailData.DISABLE)) {
                    if (contextTargetDisabled) R.string.disable_app else R.string.enable_app
                } else {
                    if (info.enabled) R.string.disable_in_settings else R.string.enable_in_settings
                })
            }
        }
        super.onCreateContextMenu(menu, v, menuInfo)
    }

    override fun onContextItemSelected(item: MenuItem): Boolean {
        val info = contextApp ?: return super.onContextItemSelected(item)
        val name = info.loadLabel(app.packageManager)
        val pkg = info.packageName
        when (item.itemId) {
            R.id.action_system_enabled -> changeSystemAppEnabled(info)
            R.id.action_package_status -> PackageStatusDialog.show(childFragmentManager, pkg, source = "apps_status")
            R.id.action_details -> openAppInfo(pkg)

            R.id.action_export_clipboard -> {
                HUI.copyText(pkg)
            }

            R.id.action_extract_apk -> extractApk(pkg)
            R.id.action_uninstall -> uninstallApp(name, pkg)
            R.id.action_reinstall -> {
                viewLifecycleOwner.lifecycleScope.launch {
                    if (AppManager.reinstallApp(pkg)) updateAppList()
                    else _binding?.root?.showActionFeedback(getString(R.string.operation_failed, name))
                }
            }

            else -> return super.onContextItemSelected(item)
        }
        return true
    }

    private fun openAppInfo(pkg: String) {
        if (!HUI.startActivity(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, HPackages.packageUri(pkg))) {
            binding.root.showActionFeedback(getString(R.string.app_info_unavailable))
        }
    }

    private fun changeSystemAppEnabled(info: ApplicationInfo) {
        val pkg = info.packageName
        val mode = HailData.workingMode
        val disable = contextTargetDisabled
        val trace = DecisionLog.change("apps_menu", disable, mode, pkg)
        if (!mode.endsWith(HailData.DISABLE)) {
            trace?.event("android_settings", pkg, "reason" to "Selected mode delegates enable and disable to Android Settings")
            openAppInfo(pkg)
            return
        }
        // The action was labelled from this snapshot. Repeating it must never reverse a newer change.
        viewLifecycleOwner.lifecycleScope.launch {
            binding.root.showActionFeedback(null)
            try {
                val result = AppManager.changeFrozen(listOf(pkg), disable, mode = mode, trace = trace)
                if (disable) FreezeFeedback.show(result)
                if (_binding != null && result.changed.isEmpty()) updateAppList()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                trace?.error("apps_menu", pkg, error)
                if (disable) FreezeFeedback.showFailure()
                if (_binding != null) updateAppList()
            }
        }
    }

    private fun extractApk(pkg: String) {
        exportApkPkg = pkg
        exportApk.launch(HPackages.getUnhiddenPackageInfoOrNull(pkg)?.exportFileName ?: pkg)
    }

    private fun uninstallApp(name: CharSequence, pkg: String) {
        when {
            HPackages.isAppUninstalled(pkg) -> binding.root.showActionFeedback(getString(R.string.app_not_installed))

            pkg == app.packageName -> {
                when {
                    HPolicy.isDeviceOwnerActive -> activity.ownerRemoveDialog()
                    HPolicy.isProfileOwner -> HPolicy.removeProfileOwner()
                    HPolicy.isAdminActive -> HPolicy.removeActiveAdmin()
                    else -> showUninstallDialog(name, pkg)
                }
            }

            HailData.workingMode == HailData.MODE_DEFAULT -> viewLifecycleOwner.lifecycleScope.launch {
                AppManager.uninstallApp(pkg)
            }
            else -> showUninstallDialog(name, pkg)
        }
    }

    private fun showUninstallDialog(name: CharSequence, pkg: String) {
        PrivateDialogBuilder(activity).setTitle(name).setMessage(R.string.msg_uninstall)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    if (AppManager.uninstallApp(pkg)) updateAppList()
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    override fun onItemCheckedChange(
        buttonView: CompoundButton, isChecked: Boolean, packageName: String
    ) {
        if (isChecked) HailData.addCheckedApp(packageName)
        else HailData.removeCheckedApp(packageName)
        buttonView.isChecked = HailData.isChecked(packageName)
        model.setChecked(packageName, buttonView.isChecked)
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_apps, menu)
        menu.findItem(R.id.action_checked_battery).isVisible = battery.supported
        val searchView = menu.findItem(R.id.action_search).actionView as SearchView
        if (HailData.nineKeySearch) {
            val editText = searchView.findViewById<EditText>(androidx.appcompat.R.id.search_src_text)
            editText.inputType = InputType.TYPE_CLASS_PHONE
        }
        if (model.requestedQuery.isNotEmpty()) {
            menu.findItem(R.id.action_search).expandActionView()
            searchView.setQuery(model.requestedQuery, false)
            searchView.clearFocus()
        }
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String): Boolean {
                model.postQuery(newText, if (newText.isEmpty()) 0L else 150L)
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                model.postQuery(query, 0L)
                return true
            }
        })
    }

    override fun onPrepareMenu(menu: Menu) {
        super.onPrepareMenu(menu)
        menu.findItem(
            when (HailData.sortBy) {
                HailData.SORT_INSTALL -> R.id.sort_by_install
                HailData.SORT_UPDATE -> R.id.sort_by_update
                HailData.SORT_RISK_RECOMMENDED -> R.id.sort_by_risk_recommended
                HailData.SORT_RISK_UNSAFE -> R.id.sort_by_risk_unsafe
                HailData.SORT_TRACKERS -> R.id.sort_by_trackers
                else -> R.id.sort_by_name
            }
        ).isChecked = true
        syncSortControl()
        syncRiskFilterControl()
        menu.findItem(
            if (HailData.filterSystemApps) R.id.filter_system_apps else R.id.filter_user_apps
        ).isChecked = true
        menu.findItem(R.id.filter_frozen_apps).isChecked = HailData.filterFrozenApps
        menu.findItem(R.id.filter_unfrozen_apps).isChecked = HailData.filterUnfrozenApps
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.sort_by_name -> changeAppsSort(HailData.SORT_NAME, item)
            R.id.sort_by_install -> changeAppsSort(HailData.SORT_INSTALL, item)
            R.id.sort_by_update -> changeAppsSort(HailData.SORT_UPDATE, item)
            R.id.sort_by_risk_recommended -> changeAppsSort(HailData.SORT_RISK_RECOMMENDED, item)
            R.id.sort_by_risk_unsafe -> changeAppsSort(HailData.SORT_RISK_UNSAFE, item)
            R.id.sort_by_trackers -> changeAppsSort(HailData.SORT_TRACKERS, item)
            R.id.action_tracker_settings -> showPrivacySettings()
            R.id.action_tracker_scan -> {
                model.scanApps()
            }
            R.id.action_tracker_select_filtered -> selectFilteredApps()
            R.id.action_checked_battery -> {
                val checked = HailData.checkedList.mapTo(hashSetOf()) { it.packageName }
                val selected = (visiblePackages() ?: return true).filter { it in checked }
                if (selected.isEmpty()) {
                    Snackbar.make(binding.root, R.string.rog_battery_empty, Snackbar.LENGTH_LONG).show()
                } else battery.review(selected)
            }
            R.id.filter_user_apps -> changeAppsFilter(HailData.FILTER_USER_APPS, item)
            R.id.filter_system_apps -> changeAppsFilter(HailData.FILTER_SYSTEM_APPS, item)

            R.id.filter_frozen_apps -> changeAppsFilter(HailData.FILTER_FROZEN_APPS, item)
            R.id.filter_unfrozen_apps -> changeAppsFilter(HailData.FILTER_UNFROZEN_APPS, item)
            else -> return false
        }
        return true
    }

    private fun changeAppsSort(sort: String, item: MenuItem) {
        item.isChecked = true
        HailData.changeAppsSort(sort)
        syncSortControl()
        updateDisplayAppList()
        binding.recyclerView.scrollToPosition(0)
    }

    private fun changeAppsFilter(filter: String, item: MenuItem) {
        when (item.itemId) {
            R.id.filter_user_apps -> {
                item.isChecked = true
                HailData.changeAppsFilter(filter, item.isChecked)
                HailData.changeAppsFilter(HailData.FILTER_SYSTEM_APPS, false)
            }

            R.id.filter_system_apps -> {
                item.isChecked = true
                HailData.changeAppsFilter(filter, item.isChecked)
                HailData.changeAppsFilter(HailData.FILTER_USER_APPS, false)
            }

            else -> {
                if (!ListAdmission.stateAllowed(filter == HailData.FILTER_FROZEN_APPS, !item.isChecked,
                        HailData.filterFrozenApps, HailData.filterUnfrozenApps)) {
                    binding.root.showActionFeedback(getString(R.string.apps_keep_one_state))
                    return
                }
                item.isChecked = !item.isChecked
                HailData.changeAppsFilter(filter, item.isChecked)
            }
        }
        updateDisplayAppList()
    }

    private fun updateAppList() = model.updateAppList()
    private fun updateDisplayAppList() = model.updateDisplayAppList()

    override fun onResume() {
        super.onResume()
        syncRiskFilterControl()
        model.updateAppList(refreshRoles = true)
    }

    override fun onDestroyView() {
        contextApp = null
        binding.appsSort.onItemSelectedListener = null
        binding.appsRiskFilter.onItemSelectedListener = null
        binding.appsPrivacyFilter.onItemSelectedListener = null
        binding.recyclerView.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
