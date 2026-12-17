package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.ui.MainActivity.Companion.EXTRA_OPEN_FIREWALL
import com.aistra.hail.firewall.ui.MainActivity.Companion.PREF_NAME
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SELECTED_APPS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SELECTED_COUNT
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_FAVORITE_APPS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_FIREWALL_ENABLED
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_ACTIVE_PACKAGES
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_FIREWALL_SAVED_ELAPSED
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SKIP_ENABLE_CONFIRM
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SKIP_ERROR_DIALOG
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SKIP_ANDROID11_INFO
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_KEEP_ERROR_APPS_SELECTED
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SHOW_SYSTEM_APPS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SHOW_OTHER_PROFILES
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SHOW_APP_INFO_BUTTON
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_MOVE_SELECTED_TOP
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_HIDE_UNBLOCKABLE_APPS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_HIDE_NO_INTERNET_APPS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SELECTED_FONT
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_USE_DYNAMIC_COLOR
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_USE_AMOLED_BLACK
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_USE_MONOCHROME
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_NIGHT_MODE
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_FIREWALL_MODE
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SCREEN_LOCK_DELAY_SECONDS
import com.aistra.hail.firewall.ui.MainActivity.Companion.DEFAULT_SCREEN_LOCK_DELAY_SECONDS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SMART_FOREGROUND_APP
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_AUTO_ENABLE_ON_SHIZUKU_START
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SHIZUKU_SERVER_ID
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_APPLY_ROOT_RULES_AFTER_REBOOT
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_WORKING_MODE
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SORT_ORDER
import com.aistra.hail.firewall.ui.MainActivity.Companion.ACTION_FIREWALL_STATE_CHANGED
import com.aistra.hail.firewall.ui.MainActivity.Companion.EXTRA_FIREWALL_ENABLED
import com.aistra.hail.firewall.ui.MainActivity.Companion.ACTION_FIREWALL_CONTROL
import com.aistra.hail.firewall.ui.MainActivity.Companion.EXTRA_PACKAGES_CSV
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_FIREWALL_UPDATE_TS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_APP_MONITOR_ENABLED
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_AUTO_FIREWALL_NEW_APPS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SHOW_FIREWALL_STATUS_NOTIFICATION
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_APP_MODES
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_MOBILE_ONLY_APPS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_PROFILES
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_ACTIVE_PROFILE_ID
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_AUTO_ENABLE_ON_PROFILE_ACTIVATE
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_TILE_COLLAPSE_SHADE
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_REMEMBER_DISABLED_APPS
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_LAST_SEEN_CHANGELOG
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_AUTO_CHECK_UPDATES
import com.aistra.hail.firewall.ui.MainActivity.Companion.KEY_SKIPPED_UPDATE
import com.aistra.hail.firewall.ui.MainActivity.Companion.ACTION_APP_INSTALLED
import com.aistra.hail.firewall.ui.MainActivity.Companion.ACTION_PROFILE_CONTROL
import com.aistra.hail.firewall.ui.MainActivity.Companion.EXTRA_PROFILE_NAME
import com.aistra.hail.firewall.ui.MainActivity.Companion.EXTRA_PROFILE_ID
import com.aistra.hail.firewall.ui.MainActivity.Companion.changelogId

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Path
import androidx.core.animation.doOnEnd
import com.aistra.hail.firewall.utils.MorphIconDrawable
import android.Manifest
import android.app.Activity
import androidx.core.content.ContextCompat
import com.aistra.hail.firewall.security.AppLock
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.os.SystemClock
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.widget.TooltipCompat
import com.aistra.hail.firewall.firewall.NetworkControls
import com.aistra.hail.firewall.firewall.NetworkScope
import android.widget.ImageView
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.SearchView
import com.google.android.material.progressindicator.CircularProgressIndicator
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.core.view.WindowInsetsCompat
import com.aistra.hail.firewall.services.AppMonitorService
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.services.ScreenLockMonitorService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.aistra.hail.firewall.adapters.AppListAdapter
import com.aistra.hail.firewall.adapters.SelectedAppsAdapter
import com.aistra.hail.firewall.adapters.ErrorDetailsAdapter
import com.aistra.hail.firewall.model.AppInfo
import com.aistra.hail.firewall.repo.FirewallStateRepository
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.BuildConfig
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FirewallOperationReceipt
import com.aistra.hail.firewall.utils.FirewallProtectionState
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.UpdateChecker
import com.aistra.hail.firewall.utils.WhitelistFilter
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.adapters.ErrorEntry
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.shell.RootShellExecutor
import com.aistra.hail.firewall.shell.ShellExecutorProvider
import com.aistra.hail.firewall.shell.ShellResult
import com.aistra.hail.firewall.receivers.ScreenLockModeReceiver
import com.aistra.hail.firewall.utils.ShizukuPackageResolver
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.firewall.FirewallCommands
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.utils.AppIds
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.CrossUserAppInfo
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.trackers.TrackerRepository
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerScanner
import com.aistra.hail.firewall.trackers.ui.TrackerDetailsDialog
import com.aistra.hail.firewall.trackers.ui.TrackerDisplaySettings
import com.aistra.hail.firewall.trackers.ui.TrackerFilter
import com.aistra.hail.firewall.trackers.ui.TrackerPresentation
import org.json.JSONArray
import org.json.JSONObject

class FirewallFragment : FirewallFragmentHost() {
    companion object {
        private const val FADE_IN_DURATION_MS = 300L
        private const val FADE_OUT_DURATION_MS = 220L
        private const val PROGRESS_SHOW_DELAY_MS = 250L
        private const val PROGRESS_MIN_VISIBLE_MS = 550L
        private const val REQUEST_NOTIFICATIONS_TOUR = 1002
        private const val TOUR_DEMO_APPS = 15
        private const val TOUR_DEMO_MS = 90L
        private const val TOUR_DEMO_HOLD_MS = 1200L
        private const val TOUR_PROGRESS_MS = 2500L
        private const val KEY_APPS_CACHE_JSON = "apps_cache_json_v1"
        private const val KEY_TRACKER_FILTER = "tracker_filter"
    }

    private val recyclerViewRef = viewReference<RecyclerView>()
    private var recyclerView by recyclerViewRef
    private val appListAdapterRef = viewReference<AppListAdapter>()
    private var appListAdapter by appListAdapterRef
    private val firewallToggleRef = viewReference<com.google.android.material.materialswitch.MaterialSwitch>()
    private var firewallToggle by firewallToggleRef
    private val firewallProgressRef = viewReference<View>()
    private var firewallProgress by firewallProgressRef
    private val searchViewRef = viewReference<SearchView>()
    private var searchView by searchViewRef
    private val selectedCountTextRef = viewReference<TextView>()
    private var selectedCountText by selectedCountTextRef
    private val appListLoadingContainerRef = viewReference<View>()
    private var appListLoadingContainer by appListLoadingContainerRef
    private val appListRefreshIndicatorRef = viewReference<View>()
    private var appListRefreshIndicator by appListRefreshIndicatorRef
    private val appListEmptyContainerRef = viewReference<View>()
    private var appListEmptyContainer by appListEmptyContainerRef
    private val appListEmptyTitleRef = viewReference<TextView>()
    private var appListEmptyTitle by appListEmptyTitleRef
    private val appListEmptyMessageRef = viewReference<TextView>()
    private var appListEmptyMessage by appListEmptyMessageRef
    private val appListEmptyActionRef = viewReference<com.google.android.material.button.MaterialButton>()
    private var appListEmptyAction by appListEmptyActionRef
    private val backendBannerRef = viewReference<View>()
    private var backendBanner by backendBannerRef
    private val backendBannerMessageRef = viewReference<TextView>()
    private var backendBannerMessage by backendBannerMessageRef
    private val backendBannerActionRef = viewReference<com.google.android.material.button.MaterialButton>()
    private var backendBannerAction by backendBannerActionRef
    private val backendBannerOpenShizukuRef = viewReference<com.google.android.material.button.MaterialButton>()
    private var backendBannerOpenShizuku by backendBannerOpenShizukuRef
    private val appList = mutableListOf<AppInfo>()
    private val filteredAppList = mutableListOf<AppInfo>()
    private var isFirewallEnabled = false
    private var currentQuery = ""
    private var preSearchScroll: android.os.Parcelable? = null
    private var showSystemApps = false 
    private var showOtherProfiles = false
    private var moveSelectedTop = false
    private var hideUnblockableApps = false
    private var hideNoInternetApps = false
    private var firewallMode = FirewallMode.DEFAULT
    private enum class SortOrder { NAME_ASC, NAME_DESC, INSTALL_TIME, MODE, TRACKER_COUNT }
    private var currentSortOrder = SortOrder.NAME_ASC
    private var currentTrackerFilter = TrackerFilter.ALL
    private var trackerResults: Map<String, TrackerScanner.ScanResult> = emptyMap()
    private var trackerRefreshPosted = false
    private val trackerRefreshRunnable = Runnable {
        trackerRefreshPosted = false
        if (appListAdapterRef.isInitialized) {
            appListAdapter.setTrackerResults(trackerResults)
            if (currentTrackerFilter != TrackerFilter.ALL || currentSortOrder == SortOrder.TRACKER_COUNT) {
                sortAndFilterApps(preserveScrollPosition = true)
            }
        }
    }

    private lateinit var sharedPreferences: SharedPreferences

    private var firewallRepo: FirewallStateRepository? = null
    private var backendBannerJob: kotlinx.coroutines.Job? = null
    private var authorizationJob: kotlinx.coroutines.Job? = null
    private var lastAutoEnableGeneration: Long? = null

    private var defaultItemAnimator: RecyclerView.ItemAnimator? = null
    private var isAppListLoadingVisible = false
    private var isFirewallProcessRunning = false

    private var profileEnableActive = false
    private val skipDimForProfileEnable: Boolean
        get() = profileEnableActive && firewallMode != FirewallMode.DEFAULT
    private val listDimmed: Boolean
        get() = !firewallMode.allowsDynamicSelection() &&
            (isFirewallProcessRunning || (isFirewallEnabled && !skipDimForProfileEnable))

    private var profileEnableRequested = false
    private var isEnablingProcess = false
    private var lastSelectedCountToastTime = 0L
    private var selectedCountAnimator: ValueAnimator? = null
    private var sortFilterRunnable = Runnable {}

    private fun observeSharedShizuku() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                FirewallShizukuConnection.states().collect { state ->
                    if (currentWorkingMode() != WorkingMode.SHIZUKU || nativeBackendUnavailable()) return@collect
                    refreshBackendBanner()
                    if (!state.ready) {
                        pendingAutoEnable = false
                        pendingAutoEnableSelectedApps = null
                        return@collect
                    }
                    if (lastAutoEnableGeneration == state.generation) return@collect
                    lastAutoEnableGeneration = state.generation
                    // The same permission result must never launch an automatic
                    // enable in addition to the explicit user's pending action.
                    if (authorizationJob?.isActive != true &&
                        ManualFirewallState.intent(sharedPreferences) &&
                        sharedPreferences.getBoolean(KEY_AUTO_ENABLE_ON_SHIZUKU_START, false) &&
                        !loadFirewallEnabled() && !isFirewallProcessRunning) autoEnableOnShizukuStart()
                }
            }
        }
    }

    private fun autoEnableOnShizukuStart(selectedPkgs: List<String> = loadSelectedApps().toList()) {
        if (currentWorkingMode() != WorkingMode.SHIZUKU || nativeBackendUnavailable() ||
            !ManualFirewallState.intent(sharedPreferences) ||
            !sharedPreferences.getBoolean(KEY_AUTO_ENABLE_ON_SHIZUKU_START, false) ||
            !FirewallShizukuConnection.refresh().ready || isFirewallProcessRunning || loadFirewallEnabled()) return
        if (selectedPkgs.isEmpty() && !firewallMode.allowsDynamicSelection()) return
        val targetPkgs = getTargetPackagesToBlock(selectedPkgs)
        val allowPkgs = getWhitelistAllowPackages(selectedPkgs)
        when {
            sharedPreferences.getBoolean(KEY_SKIP_ENABLE_CONFIRM, false) -> applyFirewallState(true, targetPkgs, allowPkgs)
            viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ->
                showFirewallConfirmDialog(appList.filter { targetPkgs.contains(it.key) }, targetPkgs, allowPkgs)
            else -> {
                pendingAutoEnable = true
                pendingAutoEnableSelectedApps = selectedPkgs
            }
        }
    }

    private var suppressToggleListener = false
    private val activeFirewallPackages = mutableSetOf<String>()
    private enum class Category { NONE, FAVORITES, SYSTEM, SELECTED, UNSELECTED, USER, PROFILE }
    private var currentCategory: Category = Category.NONE
    private var currentProfileUserId: Int = -1
    private val profileChipIds = LinkedHashMap<Int, Int>()
    
    private var pendingAutoEnable = false
    private var pendingAutoEnableSelectedApps: List<String>? = null

    private var appListRefreshPending = true
    private var restoredExpandedRules: Set<String>? = null

    private val packageBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val action = intent?.action ?: return
            val pkg = intent.data?.schemeSpecificPart ?: return

            when (action) {
                Intent.ACTION_PACKAGE_REMOVED -> {
                    val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    if (replacing) return
                    handlePackageRemoved(pkg)
                }
                Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED -> {
                    handlePackageAdded(pkg)
                }
            }
        }
    }

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (view == null || !appListAdapterRef.isInitialized) return@registerForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            showSystemApps = sharedPreferences.getBoolean(KEY_SHOW_SYSTEM_APPS, false)
        showOtherProfiles = sharedPreferences.getBoolean(KEY_SHOW_OTHER_PROFILES, false)
            moveSelectedTop = sharedPreferences.getBoolean(KEY_MOVE_SELECTED_TOP, false)
            firewallMode = FirewallMode.fromName(sharedPreferences.getString(KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
            updateFirewallToggleThumbIcon()
            appListRefreshPending = false
            loadInstalledApps(forceProfileRefresh = true)
            updateCategoryChips()
            
            if (isFirewallEnabled) applyListInteractionState()
            appListAdapter.setMode(firewallMode)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflateFirewall(inflater, R.layout.hail_fw_activity_main, container)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        sharedPreferences = requireContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        currentQuery = savedInstanceState?.getString("firewall_query") ?: currentQuery
        restoredExpandedRules = savedInstanceState?.getStringArrayList("firewall_expanded_rules")?.toSet()
        isFirewallEnabled = loadFirewallEnabled()


        val prefs = requireContext().getSharedPreferences("hail_firewall_ui", Context.MODE_PRIVATE)
        currentTrackerFilter = runCatching {
            TrackerFilter.valueOf(prefs.getString(KEY_TRACKER_FILTER, TrackerFilter.ALL.name)!!)
        }.getOrDefault(TrackerFilter.ALL)
        val firstRun = !prefs.getBoolean("onboarding_complete", false)
        if (firstRun) {
            prefs.edit().putBoolean("onboarding_complete", true).apply()
            sharedPreferences.edit()
                .putString(KEY_LAST_SEEN_CHANGELOG, changelogId(firewallContext))
                .putString(KEY_FIREWALL_MODE, FirewallMode.ADAPTIVE.name)
                .putBoolean(KEY_SKIP_ENABLE_CONFIRM, true)
                .apply()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS_TOUR)
            }
        }

        if (sharedPreferences.getBoolean(KEY_AUTO_CHECK_UPDATES, false)) viewLifecycleOwner.lifecycleScope.launch {
            val release = withContext(Dispatchers.IO) { runCatching { UpdateChecker.fetchLatest() }.getOrNull() }
            val fresh = release != null && release.tag != sharedPreferences.getString(KEY_SKIPPED_UPDATE, null)
            val installedVersion = UpdateChecker.installedVersion(firewallContext)
            if (fresh && installedVersion != null && UpdateChecker.isNewer(release!!.tag, installedVersion)) {
                UpdateChecker.showDialog(firewallContext, release)
            }
        }

        findViewById<TextView>(R.id.hail_fw_appTitle).setText(R.string.hail_fw_firewall_rules_title)
        updateForegroundAccessShortcut()

        if (sharedPreferences.getBoolean(KEY_APP_MONITOR_ENABLED, false) ||
            sharedPreferences.getBoolean(KEY_AUTO_FIREWALL_NEW_APPS, false) ||
            sharedPreferences.getBoolean(KEY_SHOW_FIREWALL_STATUS_NOTIFICATION, false)) {
            val monitorIntent = Intent(firewallContext, AppMonitorService::class.java)
            ContextCompat.startForegroundService(requireContext(), monitorIntent)
        }

        if (sharedPreferences.getBoolean(com.aistra.hail.firewall.services.FloatingButtonService.KEY_FLOATING_BUTTON_ENABLED, false)) {
            com.aistra.hail.firewall.services.FloatingButtonService.start(firewallContext)
        }

        showChangelogDialogIfNeeded()


        val workingMode = sharedPreferences.getString(KEY_WORKING_MODE, "SHIZUKU") ?: "SHIZUKU"
        if (workingMode == com.aistra.hail.firewall.WorkingMode.LADB.name) {
            val ladbManager = com.aistra.hail.firewall.ladb.LadbManager.getInstance(firewallContext)
            if (ladbManager.isPaired() && !ladbManager.isConnected()) {
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    ladbManager.connect()
                }
            }
        }

        val settingsButton: View? = findViewById(R.id.hail_fw_settingsButton)
        settingsButton?.setOnClickListener {
            val intent = Intent(firewallContext, SettingsActivity::class.java)
            settingsLauncher.launch(intent)
        }

        val profileButton: View? = findViewById(R.id.hail_fw_profileButton)
        profileButton?.setOnClickListener { showProfilesSheet() }
        updateProfileButtonIcon()
        com.aistra.hail.firewall.profiles.ProfileTileSlots.refreshTiles(firewallContext)

        val sortButton: View? = findViewById(R.id.hail_fw_sortButton)
        sortButton?.setOnClickListener { showSortDialog() }
        findViewById<View>(R.id.hail_fw_batchRulesButton).apply {
            setOnClickListener { showBatchRules() }
            TooltipCompat.setTooltipText(this, getString(R.string.hail_fw_rule_batch))
        }

        showSystemApps = sharedPreferences.getBoolean(KEY_SHOW_SYSTEM_APPS, false)
        showOtherProfiles = sharedPreferences.getBoolean(KEY_SHOW_OTHER_PROFILES, false)
        moveSelectedTop = sharedPreferences.getBoolean(KEY_MOVE_SELECTED_TOP, false)
        hideUnblockableApps = sharedPreferences.getBoolean(KEY_HIDE_UNBLOCKABLE_APPS, false)
        hideNoInternetApps = sharedPreferences.getBoolean(KEY_HIDE_NO_INTERNET_APPS, false)
        firewallMode = FirewallMode.fromName(sharedPreferences.getString(KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
        currentSortOrder = try {
            SortOrder.valueOf(sharedPreferences.getString(KEY_SORT_ORDER, SortOrder.NAME_ASC.name) ?: SortOrder.NAME_ASC.name)
        } catch (e: Exception) {
            SortOrder.NAME_ASC
        }

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.hail_fw_main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // Hail owns system-bar insets around the tab; only move the floating button for the IME.
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.findViewById<View>(R.id.hail_fw_scrollTopButton).translationY = -(ime - systemBars.bottom).coerceAtLeast(0).toFloat()
            insets
        }


        firewallRepo = FirewallStateRepository(requireContext().applicationContext)
        firewallRepo?.let { repo ->
            var lastProtectionError: String? = null
            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    repo.state.collect { state ->
                        isFirewallEnabled = state.enabled
                        activeFirewallPackages.clear()
                        activeFirewallPackages.addAll(state.activePackages)

                        if (firewallToggleRef.isInitialized) {
                            setToggleChecked(state.manualIntent)
                        }

                        updateProtectionStatus(state)
                        syncSelectionFromState(state)

                        appListAdapter.setSelectionEnabled(!state.enabled || firewallMode.allowsDynamicSelection())
                        appListAdapter.setMobileOnlyPackages(state.mobileOnlyApps)
                        applyListInteractionState()

                        updateSelectedCount()
                        updateInteractiveViews()
                        if (lastProtectionError != state.foregroundProtectionError) {
                            lastProtectionError = state.foregroundProtectionError
                            refreshBackendBanner()
                        }
                    }
                }
            }
        }

        setupFirewallToggle()
        updateFirewallToggleThumbIcon()
        setupSearchView()
        setupSelectAllCheckbox()
        setupRecyclerView()
        observeTrackerResults()
        updateTrackerFilterChip()
        firewallProgressFader = DelayedFader(firewallProgress)
        appListLoadingFader = DelayedFader(appListLoadingContainer)
        appListRefreshFader = DelayedFader(appListRefreshIndicator)
        if (currentQuery.isNotEmpty()) searchView.setQuery(currentQuery, false)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                FirewallOperations.state.collect { operation ->
                    isFirewallProcessRunning = operation.busy
                    isEnablingProcess = operation.requestedEnabled ?: loadFirewallEnabled()
                    firewallProgressFader.set(operation.busy)
                    applyListInteractionState()
                }
            }
        }

        val scrollTopButton = findViewById<FloatingActionButton>(R.id.hail_fw_scrollTopButton)
        scrollTopButton.setOnClickListener {
            if (filteredAppList.isNotEmpty()) {
                if (UiMotion.enabled(requireContext())) recyclerView.smoothScrollToPosition(0)
                else recyclerView.scrollToPosition(0)
            }
            findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.hail_fw_firewallHeader)
                .setExpanded(true)
        }
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (rv.canScrollVertically(-1)) scrollTopButton.show() else scrollTopButton.hide()
            }
        })

        val categoryGroup = findViewById<ChipGroup>(R.id.hail_fw_categoryChipGroup)
        categoryGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = if (checkedIds.isEmpty()) -1 else checkedIds[0]
            currentCategory = when (checkedId) {
                R.id.hail_fw_chip_favorites -> Category.FAVORITES
                R.id.hail_fw_chip_system -> Category.SYSTEM
                R.id.hail_fw_chip_selected -> Category.SELECTED
                R.id.hail_fw_chip_unselected -> Category.UNSELECTED
                R.id.hail_fw_chip_user -> Category.USER
                -1 -> Category.NONE
                else -> {
                    val userId = profileChipIds.entries.firstOrNull { it.value == checkedId }?.key
                    if (userId != null) {
                        currentProfileUserId = userId
                        Category.PROFILE
                    } else {
                        Category.NONE
                    }
                }
            }
            sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true)
        }

        categoryGroup.children.forEach { bindChipMorph(it as Chip) }
        updateCategoryChips()

        val hasWarmCache = restoreAppListFromCache()
        appListRefreshPending = false
        loadInstalledApps(showLoadingIfListEmpty = !hasWarmCache)

        lastAutoEnableGeneration = null
        observeSharedShizuku()

        val savedCount = sharedPreferences.getInt(KEY_SELECTED_COUNT, 0)
        selectedCountText.text = savedCount.toString()

        isFirewallEnabled = loadFirewallEnabled()
        activeFirewallPackages.addAll(loadActivePackages())
        setToggleChecked(ManualFirewallState.intent(sharedPreferences))

        appListAdapter.setSelectionEnabled(!isFirewallEnabled || firewallMode.allowsDynamicSelection())
        updateInteractiveViews()
        applyListInteractionState()

        updateInteractiveViews()


        if (!prefs.getBoolean("tour_shown", false)) {
            prefs.edit().putBoolean("tour_shown", true).apply()
            startTour()
        }

    }

    override fun onResume() {
        super.onResume()

        if (!firewallToggleRef.isInitialized) {
            return
        }
        // A backend can change in Settings without changing any app-row model.
        // Rebind expanded/recycled rows as well as tracker badges on return.
        if (appListAdapterRef.isInitialized) appListAdapter.refreshNetworkControls()

        if (pendingAutoEnable && FirewallShizukuConnection.refresh().ready) {
            pendingAutoEnable = false
            val pkgs = pendingAutoEnableSelectedApps ?: loadSelectedApps().toList()
            pendingAutoEnableSelectedApps = null
            firewallToggle.postInView { if (!loadFirewallEnabled()) autoEnableOnShizukuStart(pkgs) }
        }

        if (!isFirewallProcessRunning) {
            setToggleChecked(ManualFirewallState.intent(sharedPreferences))
        }

        firewallMode = FirewallMode.fromName(sharedPreferences.getString(KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
        updateFirewallToggleThumbIcon()
        updateForegroundAccessShortcut()

        reconcileActiveProfile()
        updateProfileButtonIcon()
        refreshBackendBanner()

        if (!isFirewallProcessRunning) {
            isFirewallEnabled = loadFirewallEnabled()
        } else {
            setToggleChecked(isEnablingProcess)
        }
        applyListInteractionState()
        appListAdapter.setMode(firewallMode)
        appListAdapter.setInfoButtonEnabled(
            sharedPreferences.getBoolean(KEY_SHOW_APP_INFO_BUTTON, true)
        )
        val visibilityTriggeredReload = syncAppVisibilityPreferences()
        if (appListRefreshPending) {
            appListRefreshPending = false
            if (!visibilityTriggeredReload) {
                loadInstalledApps()
            }
        }
        
        ForegroundDetectionService.sync(firewallContext)

    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("firewall_query", currentQuery)
        if (appListAdapterRef.isInitialized) outState.putStringArrayList("firewall_expanded_rules",
            ArrayList(appListAdapter.expandedKeys()))
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()

        try {
            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(requireContext(), packageBroadcastReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: IllegalArgumentException) {
        } catch (e: Exception) {
        }
    }

    override fun onStop() {
        super.onStop()

        // Leaving the screen is not a package/backend change. Retain the shared
        // scan and its failed-scan backoff for the next screen or resume.
        appListRefreshPending = true

        try {
            requireContext().unregisterReceiver(packageBroadcastReceiver)
        } catch (e: IllegalArgumentException) {
        } catch (e: Exception) {
        }
    }

    override fun onDestroyView() {
        authorizationJob?.cancel()
        authorizationJob = null
        pendingAutoEnable = false
        pendingAutoEnableSelectedApps = null
        firewallRepo?.close()
        firewallRepo = null
        backendBannerJob?.cancel()
        backendBannerJob = null
        appLoadJob?.cancel()
        selectedCountAnimator?.cancel()
        profilesBottomSheet?.dismiss()
        profilesBottomSheet = null
        if (recyclerViewRef.isInitialized) {
            recyclerView.removeCallbacks(sortFilterRunnable)
            recyclerView.removeCallbacks(trackerRefreshRunnable)
            trackerRefreshPosted = false
            recyclerView.clearOnScrollListeners()
            recyclerView.adapter = null
        }
        defaultItemAnimator = null
        if (firewallProgressFaderRef.isInitialized) firewallProgressFader.dispose()
        if (appListLoadingFaderRef.isInitialized) appListLoadingFader.dispose()
        if (appListRefreshFaderRef.isInitialized) appListRefreshFader.dispose()
        super.onDestroyView()
    }

    /** One explicit permission request, shared with the host's package controls. */
    private fun authorizeSharedShizuku(onAuthorized: (() -> Unit)? = null) {
        if (authorizationJob?.isActive == true) return
        val origin = view ?: return
        authorizationJob = viewLifecycleOwner.lifecycleScope.launch {
            val granted = try {
                FirewallShizukuConnection.requestPermission()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (view !== origin || currentWorkingMode() != WorkingMode.SHIZUKU) return@launch
            refreshBackendBanner()
            if (granted && FirewallShizukuConnection.refresh().ready) {
                // Do not replay an action on a replaced or backgrounded screen.
                if (viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    onAuthorized?.invoke()
                }
                Toast.makeText(firewallContext, R.string.hail_fw_shared_shizuku_connected, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(firewallContext, R.string.hail_fw_shizuku_permission_required_message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateForegroundAccessShortcut() {
        val button = findViewById<MaterialButton>(R.id.hail_fw_foregroundAccessButton)
        button.setText(when {
            firewallMode == FirewallMode.HYBRID -> R.string.hail_fw_per_app_rules_active
            else -> R.string.hail_fw_per_app_rules_shortcut
        })
        button.contentDescription = firewallContext.getString(R.string.hail_fw_per_app_rules_shortcut_description)
        button.setOnClickListener {
            settingsLauncher.launch(Intent(firewallContext, FirewallSettingsActivity::class.java))
        }
    }

    private fun checkPermission(onAuthorized: (() -> Unit)? = null): Boolean {
        if (nativeBackendUnavailable() && !isFirewallEnabled) {
            refreshBackendBanner()
            return false
        }
        val workingMode = sharedPreferences.getString(KEY_WORKING_MODE, "SHIZUKU") ?: "SHIZUKU"
        if (workingMode == WorkingMode.ROOT.name) {
            if (RootShellExecutor.hasRootAccess()) return true

            FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
                .setTitle(firewallContext.getString(R.string.hail_fw_working_mode_root))
                .setMessage(firewallContext.getString(R.string.hail_fw_root_not_found_message))
                .setPositiveButton(firewallContext.getString(R.string.hail_fw_ok), null)
                .setCancelable(true)
                .show()
            return false
        }

        if (workingMode == WorkingMode.LADB.name) return showLadbDaemonDialog {}

        return when (FirewallShizukuConnection.refresh().status) {
            FirewallShizukuConnection.Status.READY -> true
            FirewallShizukuConnection.Status.STOPPED -> {
                showShizukuNotRunningDialog()
                false
            }
            FirewallShizukuConnection.Status.UNSUPPORTED -> {
                Toast.makeText(firewallContext, R.string.hail_fw_shizuku_version_old_toast, Toast.LENGTH_SHORT).show()
                false
            }
            FirewallShizukuConnection.Status.DENIED -> {
                Toast.makeText(firewallContext, R.string.hail_fw_grant_shizuku_permission_settings, Toast.LENGTH_LONG).show()
                false
            }
            FirewallShizukuConnection.Status.PERMISSION_REQUIRED -> {
                authorizeSharedShizuku(onAuthorized)
                false
            }
        }
    }

    private fun setupSearchView() {
        searchView = findViewById(R.id.hail_fw_searchView)
        searchView.queryHint = firewallContext.getString(R.string.hail_fw_search_app)
        (searchView.findViewById<View>(androidx.appcompat.R.id.search_edit_frame).layoutParams as ViewGroup.MarginLayoutParams).marginStart = 0

        searchView.setOnQueryTextFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                try {
                    val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                    imm.hideSoftInputFromWindow(searchView.windowToken, 0)
                } catch (_: Exception) { }
            }
        }

        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                return false
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                val layoutManager = recyclerView.layoutManager
                if (currentQuery.isEmpty() && !newText.isNullOrEmpty()) preSearchScroll = layoutManager?.onSaveInstanceState()
                currentQuery = newText ?: ""
                filterApps(currentQuery)

                val restore = preSearchScroll.takeIf { currentQuery.isEmpty() }
                if (restore != null) preSearchScroll = null
                val owner = viewLifecycleOwner
                appListAdapter.submitList(filteredAppList.toList()) {
                    if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return@submitList
                    restore?.let { layoutManager?.onRestoreInstanceState(it) }
                    updateSelectedCount()
                }
                updateEmptyState()
                return true
            }
        })

    }

    private fun setupSelectAllCheckbox() {
        selectedCountText = findViewById(R.id.hail_fw_selectedCountText)

        val gestureDetector = GestureDetector(firewallContext, object : GestureDetector.SimpleOnGestureListener() {

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!selectedCountText.isEnabled) return true
                
                val currentTime = SystemClock.elapsedRealtime()
                if (currentTime - lastSelectedCountToastTime < 4000) return true
                lastSelectedCountToastTime = currentTime

                Toast.makeText(
                    firewallContext,
                    firewallContext.getString(R.string.hail_fw_double_tap_or_long_press),
                    Toast.LENGTH_SHORT
                ).show()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!selectedCountText.isEnabled) return true

                if (firewallMode.allowsDynamicSelection() && isFirewallEnabled
                    && !checkPermission()
                ) return true

                selectedCountText.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                showBulkSelectDialog(select = true)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!selectedCountText.isEnabled) return
                selectedCountText.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showBulkSelectDialog(select = false)
            }
        })

        val counterFrame = selectedCountText.parent as View
        selectedCountText.setOnTouchListener { v, event ->
            gestureDetector.onTouchEvent(event)
            if (selectedCountText.isEnabled) when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    counterFrame.animate().scaleX(0.8f).scaleY(0.8f).setDuration(100L)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    counterFrame.animate().scaleX(1f).scaleY(1f).setDuration(350L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(4f)).start()
            }
            if (!selectedCountText.isEnabled) false else {
                v.performClick()
                true
            }
        }
    }

    private fun setupRecyclerView() {
        recyclerView = findViewById(R.id.hail_fw_recyclerView)
        appListLoadingContainer = findViewById(R.id.hail_fw_appListLoadingContainer)
        appListRefreshIndicator = findViewById(R.id.hail_fw_appListRefreshIndicator)
        appListEmptyContainer = findViewById(R.id.hail_fw_appListEmptyContainer)
        appListEmptyTitle = findViewById(R.id.hail_fw_appListEmptyTitle)
        appListEmptyMessage = findViewById(R.id.hail_fw_appListEmptyMessage)
        appListEmptyAction = findViewById(R.id.hail_fw_appListEmptyAction)
        appListEmptyAction.setOnClickListener { enableShowSystemAppsFromEmptyState() }
        backendBanner = findViewById(R.id.hail_fw_backendBanner)
        backendBannerMessage = findViewById(R.id.hail_fw_backendBannerMessage)
        backendBannerAction = findViewById(R.id.hail_fw_backendBannerAction)
        backendBannerAction.setOnClickListener { openBackendSetup() }
        backendBannerOpenShizuku = findViewById(R.id.hail_fw_backendBannerOpenShizuku)
        backendBannerOpenShizuku.setOnClickListener { ShizukuPackageResolver.launch(firewallContext) }
        recyclerView.layoutManager = LinearLayoutManager(firewallContext)
        appListAdapter = AppListAdapter(
            onAppClick = { appInfo -> handleAppClick(appInfo) },
            onAppLongClick = { appInfo ->
                toggleFavorite(appInfo)
            },
            onAppIconClick = { appInfo ->
                ProtectionDetailsDialog.show(firewallContext, viewLifecycleOwner, appInfo.key, appInfo.appName) {
                    AppInfoDialog.show(firewallContext, viewLifecycleOwner, appInfo.packageName, appInfo.appName, appInfo.userId)
                }
            },
            onAppSwitchLongClick = { app ->
                val allowedSelection = firewallMode == FirewallMode.WHITELIST
                if (app.isSelected != allowedSelection) handleAppClick(app.copy(isSelected = allowedSelection))
            },
            onAppModeClick = { app, mode -> changeAppModes(listOf(app), mode) },
            onNetworkClick = { app, scope, blocked -> changeNetworkControls(listOf(app), scope, blocked) },
            onScopeClick = { app, metered -> changeAppScopes(listOf(app), metered) },
            onExpansionChanged = { keys ->
                requireContext().getSharedPreferences("hail_firewall_ui", Context.MODE_PRIVATE).edit()
                    .putStringSet("expanded_rule_apps", keys).apply()
            },
            onTrackerClick = { app ->
                TrackerDetailsDialog.show(firewallContext, app.packageName, app.userId, app.appName,
                    owner = viewLifecycleOwner)
            },
            onTrackerVisible = { app ->
                TrackerRepository.request(requireContext(), app.packageName, app.userId, priority = true)
            }
        )
        trackerResults = TrackerRepository.results.value
        appListAdapter.setTrackerResults(trackerResults)
        appListAdapter.setMode(firewallMode)
        appListAdapter.restoreExpandedKeys(restoredExpandedRules ?: requireContext()
            .getSharedPreferences("hail_firewall_ui", Context.MODE_PRIVATE)
            .getStringSet("expanded_rule_apps", emptySet()).orEmpty())
        recyclerView.adapter = appListAdapter
        recyclerView.recycledViewPool.setMaxRecycledViews(0, 24)
        defaultItemAnimator = recyclerView.itemAnimator
        (defaultItemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false

    }

    private fun observeTrackerResults() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    TrackerRepository.results.collect { results ->
                        trackerResults = results
                        if (!trackerRefreshPosted) {
                            trackerRefreshPosted = true
                            recyclerView.postDelayed(trackerRefreshRunnable, 200L)
                        }
                    }
                }
                launch { TrackerPreferences.changes.collect { appListAdapter.refreshTrackerLabels() } }
            }
        }
    }

    private fun setTrackerFilter(filter: TrackerFilter) {
        currentTrackerFilter = filter
        requireContext().getSharedPreferences("hail_firewall_ui", Context.MODE_PRIVATE).edit()
            .putString(KEY_TRACKER_FILTER, filter.name).apply()
        updateTrackerFilterChip()
    }

    private fun updateTrackerFilterChip() {
        val chip = findViewById<Chip>(R.id.hail_fw_activeTrackerFilter)
        chip.visibility = if (currentTrackerFilter == TrackerFilter.ALL) View.GONE else View.VISIBLE
        chip.text = getString(R.string.hail_fw_privacy_filter_active, currentTrackerFilter.label(firewallContext))
        chip.closeIconContentDescription = getString(R.string.hail_fw_privacy_clear_filter)
        chip.setOnClickListener { showSortDialog() }
        chip.setOnCloseIconClickListener {
            setTrackerFilter(TrackerFilter.ALL)
            sortAndFilterApps(preserveScrollPosition = true)
        }
    }

    private fun handleAppClick(appInfo: AppInfo) {
        if (isFirewallProcessRunning || !appInfo.isSelectableIn(firewallMode == FirewallMode.WHITELIST)) {
            appListAdapter.notifyDataSetChanged()
            return
        }
        if (firewallMode.allowsDynamicSelection() && isFirewallEnabled && !checkPermission()) {
            appListAdapter.notifyDataSetChanged()
            return
        }

        val wasSelected = appList.any { it.key == appInfo.key && it.isSelected }
        if (appInfo.isSelected && !wasSelected && AppIds.isSystemUid(appInfo.uid)) {
            FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
                .setTitle(R.string.hail_fw_system_uid_rule_title)
                .setMessage(getString(R.string.hail_fw_system_uid_rule_message, AppIds.appIdOf(appInfo.uid)))
                .setNegativeButton(R.string.hail_fw_cancel) { _, _ -> appListAdapter.notifyDataSetChanged() }
                .setPositiveButton(R.string.hail_fw_system_uid_rule_apply) { _, _ -> applyAppSelection(appInfo) }
                .show()
            return
        }
        applyAppSelection(appInfo)
    }

    private fun applyAppSelection(appInfo: AppInfo) {
        val current = appList.firstOrNull { it.key == appInfo.key }
        if (isFirewallProcessRunning || current == null || current.uid != appInfo.uid ||
            !current.isSelectableIn(firewallMode == FirewallMode.WHITELIST) ||
            (firewallMode.allowsDynamicSelection() && isFirewallEnabled && !checkPermission())) {
            appListAdapter.notifyDataSetChanged()
            return
        }
        val group = AppSelectionEdits.targets(appList, listOf(appInfo), firewallMode == FirewallMode.WHITELIST)
        appList.replaceAll { if (it.key in group) it.copy(isSelected = appInfo.isSelected, appFirewallMode = appInfo.appFirewallMode) else it }
        updateSelectedCount()
        saveSelectedApps(group)
        sortAndFilterApps(preserveScrollPosition = true)

        if (isFirewallEnabled && firewallMode.allowsDynamicSelection()) {
            val shouldBlock = FirewallTargets.shouldBlockOnToggle(firewallMode, appInfo.isSelected,
                appInfo.appFirewallMode, ScreenLockModeReceiver.isDeviceLocked(requireContext()))
            val operation = FirewallOperations.delta(requireContext(), group.toList(), shouldBlock)
            viewLifecycleOwner.lifecycleScope.launch {
                showOperationResult(operation.await())
            }
        }
    }

    private fun submitInstant(onCommit: () -> Unit) {
        recyclerView.itemAnimator = null
        val owner = viewLifecycleOwner
        appListAdapter.submitList(filteredAppList.toList()) {
            if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return@submitList
            recyclerView.doOnPreDraw {
                if (owner.lifecycle.currentState != Lifecycle.State.DESTROYED) recyclerView.itemAnimator = defaultItemAnimator
            }
            onCommit()
        }
    }

    private fun selectableFilteredApps(): List<AppInfo> =
        filteredAppList.filter { it.isSelectableIn(firewallMode == FirewallMode.WHITELIST) }

    private fun showBulkSelectDialog(select: Boolean, trackerOnly: Boolean = false) {
        val selectedMode = firewallMode
        val whitelist = selectedMode == FirewallMode.WHITELIST
        val filtered = selectableFilteredApps().filter {
            it.isSelected != select && (!trackerOnly || TrackerPresentation.trackerCount(trackerResults[it.key]) > 0)
        }
        val all = if (trackerOnly) filtered else appList.filter { it.isSelected != select && it.isSelectableIn(whitelist) &&
            (showSystemApps || !it.isSystem || it.isSelected) }
        if (!trackerOnly && currentTrackerFilter != TrackerFilter.ALL && filtered.isEmpty()) {
            Toast.makeText(firewallContext, R.string.hail_fw_privacy_no_selection_targets, Toast.LENGTH_SHORT).show()
            return
        }
        if (all.isEmpty() && filtered.isEmpty()) {
            if (trackerOnly) Toast.makeText(firewallContext, R.string.hail_fw_privacy_no_tracker_targets, Toast.LENGTH_SHORT).show()
            return
        }
        val apply = applySelection@{ changed: List<AppInfo> ->
            if (firewallMode != selectedMode || isFirewallProcessRunning ||
                (firewallMode.allowsDynamicSelection() && isFirewallEnabled && !checkPermission())) return@applySelection
            val currentByKey = appList.associateBy { it.key }
            // Do not apply a dialog to a different UID after package/profile changes.
            if (changed.any { currentByKey[it.key]?.uid != it.uid }) return@applySelection
            val keys = AppSelectionEdits.targets(appList, changed, whitelist)
            for (i in appList.indices) if (appList[i].key in keys) appList[i] = appList[i].copy(isSelected = select)
            updateSelectedCount()
            saveSelectedApps(keys)
            sortAndFilterApps(preserveScrollPosition = true)
            applyBulkNetworking(keys.toList(), isSelected = select, revertOnFail = select,
                failToastRes = if (select) R.string.hail_fw_failed_to_update_rules_count else R.string.hail_fw_failed_to_unblock_count)
        }
        val dialog = FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setTitle(firewallContext.getString(if (trackerOnly) R.string.hail_fw_privacy_select_tracker_apps
                else if (select) R.string.hail_fw_select_all else R.string.hail_fw_unselect_all))
            .setNegativeButton(firewallContext.getString(R.string.hail_fw_cancel), null)
        val messages = mutableListOf<String>()
        if (select && (all + filtered).any { AppIds.isSystemUid(it.uid) }) {
            messages.add(getString(R.string.hail_fw_system_uid_rule_message_bulk))
        }
        if (trackerOnly) {
            val additional = AppSelectionEdits.targets(appList, filtered, whitelist) - filtered.map { it.key }.toSet()
            if (additional.isNotEmpty()) messages.add(getString(R.string.hail_fw_privacy_shared_uid_bulk, additional.size))
        }
        if (messages.isNotEmpty()) dialog.setMessage(messages.joinToString("\n\n"))
        val narrowed = filtered.isNotEmpty() && (trackerOnly || all.isEmpty() || currentQuery.isNotEmpty() ||
            currentCategory != Category.NONE || currentTrackerFilter != TrackerFilter.ALL)
        if (narrowed) {
            dialog.setPositiveButton(firewallContext.getString(R.string.hail_fw_bulk_only_filtered, filtered.size)) { _, _ -> apply(filtered) }
            if (!trackerOnly && all.size > filtered.size) {
                dialog.setNeutralButton(firewallContext.getString(R.string.hail_fw_bulk_all_apps, all.size)) { _, _ -> apply(all) }
            }
        } else {
            dialog.setPositiveButton(firewallContext.getString(R.string.hail_fw_bulk_all_apps, all.size)) { _, _ -> apply(all) }
        }
        dialog.show()
    }

    private fun applyBulkNetworking(keys: List<String>, isSelected: Boolean, revertOnFail: Boolean, failToastRes: Int) {
        if (!isFirewallEnabled || !firewallMode.allowsDynamicSelection() || keys.isEmpty()) return
        val block = FirewallTargets.shouldBlockOnToggle(firewallMode, isSelected)
        val operation = FirewallOperations.delta(requireContext(), keys, block)
        viewLifecycleOwner.lifecycleScope.launch { showOperationResult(operation.await()) }
    }

    private fun editableRuleTargets(chosen: List<AppInfo>): List<AppInfo> {
        if (isFirewallProcessRunning) return emptyList()
        val byKey = appList.associateBy { it.key }
        if (chosen.any { byKey[it.key]?.uid != it.uid || !it.isSelectable }) return emptyList()
        val keys = chosen.map { it.key }.toSet()
        val uids = chosen.map { it.uid }.filter { it >= 0 }.toSet()
        return appList.filter { it.isSelectable && (it.key in keys || it.uid in uids) }
    }

    private fun changeAppModes(chosen: List<AppInfo>, appMode: Int) {
        val targets = editableRuleTargets(chosen)
        if (targets.isEmpty()) return
        val operation = FirewallOperations.appModes(requireContext(), targets.associate { it.key to it.uid }, appMode)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                showOperationResult(operation.await())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(firewallContext, R.string.hail_fw_rules_store_failed, Toast.LENGTH_LONG).show()
            }
            firewallMode = FirewallMode.fromName(sharedPreferences.getString(KEY_FIREWALL_MODE, null))
            val modes = FirewallTargets.parseAppModes(sharedPreferences.getString(KEY_APP_MODES, "{}"))
            appList.replaceAll { it.copy(appFirewallMode = modes[it.key] ?: FirewallTargets.APP_MODE_INHERIT) }
            appListAdapter.setMode(firewallMode)
            reconcileActiveProfile()
            sortAndFilterApps(preserveScrollPosition = true)
            applyListInteractionState()
        }
    }

    private fun changeAppScopes(chosen: List<AppInfo>, metered: Boolean) {
        val targets = editableRuleTargets(chosen)
        if (targets.isEmpty() || !PerUidFirewall.supportsMobileOnly(firewallContext)) return
        // Admission to the application-owned queue survives closing this screen.
        val operation = FirewallOperations.scopes(requireContext(), targets.map { it.key },
            if (metered) KEY_MOBILE_ONLY_APPS else null)
        viewLifecycleOwner.lifecycleScope.launch {
            showOperationResult(operation.await())
            appListAdapter.setMobileOnlyPackages(PerUidFirewall.mobileOnlyKeys(firewallContext))
            appListAdapter.refreshNetworkControls()
        }
    }

    private fun changeNetworkControls(chosen: List<AppInfo>, scope: NetworkScope, blocked: Boolean) {
        val targets = editableRuleTargets(chosen)
        if (targets.isEmpty()) return
        val app = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { NetworkControls.setBlocked(app, targets.map { it.key }, scope, blocked) }
            result.exceptionOrNull()?.let {
                Toast.makeText(firewallContext, it.message ?: getString(R.string.hail_fw_network_unavailable), Toast.LENGTH_LONG).show()
            }
            appListAdapter.refreshNetworkControls()
        }
    }

    private fun showBatchRules() {
        val chosen = selectableFilteredApps().filter { it.isSelected }
        if (chosen.isEmpty()) {
            Toast.makeText(firewallContext, R.string.hail_fw_rule_batch_empty, Toast.LENGTH_SHORT).show()
            return
        }
        if (isFirewallProcessRunning) return
        val density = resources.displayMetrics.density
        val content = LinearLayout(firewallContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (16 * density).toInt(), (20 * density).toInt(), (16 * density).toInt())
            setBackgroundResource(R.drawable.hail_fw_sheet_rounded_top_bg)
        }
        content.addView(TextView(firewallContext).apply {
            text = getString(R.string.hail_fw_rule_batch_title, chosen.size)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
        })
        content.addView(TextView(firewallContext).apply {
            text = getString(R.string.hail_fw_rule_batch_scope)
            setPadding(0, (4 * density).toInt(), 0, (12 * density).toInt())
        })
        if (firewallMode == FirewallMode.WHITELIST || firewallMode == FirewallMode.FOCUS_TRACKER) {
            content.addView(TextView(firewallContext).apply {
                val global = if (firewallMode == FirewallMode.WHITELIST)
                    R.string.hail_fw_firewall_mode_whitelist else R.string.hail_fw_firewall_mode_focus_tracker
                text = getString(R.string.hail_fw_rules_global_override, getString(global))
                TooltipCompat.setTooltipText(this, getString(R.string.hail_fw_rules_global_help))
            })
        }
        val scroll = ScrollView(firewallContext).apply { addView(content) }
        val sheet = InlineBottomSheet(requireActivity(), scroll, predictiveBack = true, owner = viewLifecycleOwner)
        fun option(label: Int, help: Int, enabled: Boolean = true, action: () -> Unit) {
            content.addView(MaterialButton(firewallContext).apply {
                setText(label)
                isAllCaps = false
                isEnabled = enabled
                TooltipCompat.setTooltipText(this, getString(help))
                setOnClickListener { sheet.dismiss(); action() }
            })
        }
        option(R.string.hail_fw_scope_all_short, R.string.hail_fw_scope_all_help,
            PerUidFirewall.supportsMobileOnly(firewallContext)) { changeAppScopes(chosen, false) }
        option(R.string.hail_fw_scope_metered_short, R.string.hail_fw_scope_metered_help,
            PerUidFirewall.supportsMobileOnly(firewallContext)) { changeAppScopes(chosen, true) }
        option(R.string.hail_fw_rule_always, R.string.hail_fw_rule_help_always) { changeAppModes(chosen, FirewallTargets.APP_MODE_INHERIT) }
        option(R.string.hail_fw_rule_screen_off, R.string.hail_fw_rule_help_screen) { changeAppModes(chosen, FirewallTargets.APP_MODE_SCREEN_LOCK) }
        option(R.string.hail_fw_rule_foreground_only, R.string.hail_fw_rule_help_foreground) { changeAppModes(chosen, FirewallTargets.APP_MODE_SMART_FOREGROUND) }
        sheet.show()
    }

    private fun revertSelection(keys: List<String>, isSelected: Boolean) {
        for (pkg in keys) {
            val idx = appList.indexOfFirst { it.key == pkg }
            if (idx != -1) appList[idx] = appList[idx].copy(isSelected = isSelected)
        }
        updateSelectedCount()
        saveSelectedApps()
        sortAndFilterApps(preserveScrollPosition = true)
    }

    private fun toggleFavorite(appInfo: AppInfo) {
        val idx = appList.indexOfFirst { it.key == appInfo.key }
        if (idx != -1) {
            val newFavoriteState = !appList[idx].isFavorite
            appList[idx] = appList[idx].copy(isFavorite = newFavoriteState)
            
            saveFavoriteApps()
            
            if (currentCategory == Category.FAVORITES && !newFavoriteState) {
                filteredAppList.removeAll { it.key == appInfo.key }
            } else if (currentCategory == Category.FAVORITES && newFavoriteState) {
                val filteredIdx = filteredAppList.indexOfFirst { it.key == appInfo.key }
                if (filteredIdx != -1) {
                    filteredAppList[filteredIdx] = appList[idx]
                }
            } else {
                val filteredIdx = filteredAppList.indexOfFirst { it.key == appInfo.key }
                if (filteredIdx != -1) {
                    filteredAppList[filteredIdx] = appList[idx]
                }
            }
            
            appListAdapter.submitList(filteredAppList.toList())
            updateEmptyState()
        }
    }

    private fun saveFavoriteApps() {
        val favoritePackages = appList.filter { it.isFavorite }.map { it.key }.toSet()
        sharedPreferences.edit()
            .putStringSet(KEY_FAVORITE_APPS, favoritePackages)
            .apply()
    }

    private fun loadFavoriteApps(): Set<String> {
        return sharedPreferences.getStringSet(KEY_FAVORITE_APPS, emptySet()) ?: emptySet()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun filterApps(query: String) {
        filteredAppList.clear()

        val baseList: List<AppInfo> = when (currentCategory) {
            Category.NONE -> appList
            Category.FAVORITES -> appList.filter { it.isFavorite }
            Category.SYSTEM -> appList.filter { it.isSystem }
            Category.USER -> appList.filter { !it.isSystem }
            Category.SELECTED -> appList.filter { it.isSelected }
            Category.UNSELECTED -> appList.filter { !it.isSelected }
            Category.PROFILE -> appList.filter { it.userId == currentProfileUserId }
        }.filter { app ->
            (currentCategory == Category.SYSTEM || showSystemApps || !app.isSystem) &&
                !(hideUnblockableApps && !AppIds.isBlockable(app.uid)) &&
                !(hideNoInternetApps && !app.hasInternet) &&
                currentTrackerFilter.matches(trackerResults[app.key])
        }

        if (query.isEmpty()) {
            filteredAppList.addAll(baseList)
        } else {
            val searchQuery = query.lowercase()
            filteredAppList.addAll(baseList.filter {
                it.appName.lowercase().contains(searchQuery) ||
                it.packageName.lowercase().contains(searchQuery)
            })
        }
    }

    private fun showSortDialog() {
        val sheetView = LayoutInflater.from(firewallContext).inflate(R.layout.hail_fw_sheet_sort, null)
        val sheet = InlineBottomSheet(requireActivity(), sheetView, predictiveBack = true, owner = viewLifecycleOwner)

        val radioGroup = sheetView.findViewById<RadioGroup>(R.id.hail_fw_radioGroupSort)
        val checkboxShowSystem = sheetView.findViewById<MaterialCheckBox>(R.id.hail_fw_checkboxShowSystemApps)
        val checkboxShowOtherProfiles = sheetView.findViewById<MaterialCheckBox>(R.id.hail_fw_checkboxShowOtherProfiles)
        val trackerGroup = sheetView.findViewById<ChipGroup>(R.id.hail_fw_trackerFilterGroup)
        var pendingTrackerFilter = currentTrackerFilter
        TrackerFilter.entries.forEach { filter ->
            trackerGroup.addView(Chip(firewallContext).apply {
                id = View.generateViewId()
                text = filter.label(firewallContext)
                isCheckable = true
                isChecked = filter == currentTrackerFilter
                setOnCheckedChangeListener { _, checked -> if (checked) pendingTrackerFilter = filter }
            })
        }
        val scanStatus = sheetView.findViewById<TextView>(R.id.hail_fw_trackerScanStatus)
        val scanStatusJob = viewLifecycleOwner.lifecycleScope.launch {
            TrackerRepository.results.collect { results ->
                val checked = appList.count { results[it.key] != null }
                val complete = appList.count { (results[it.key] as? TrackerScanner.ScanResult.Success)?.complete == true }
                scanStatus.text = getString(R.string.hail_fw_privacy_scan_progress, checked, appList.size, complete)
            }
        }
        sheetView.findViewById<MaterialButton>(R.id.hail_fw_scanTrackerApps).setOnClickListener {
            TrackerRepository.requestAll(requireContext(), appList.map { it.packageName to it.userId }, force = true)
            Toast.makeText(firewallContext, R.string.hail_fw_privacy_scan_queued, Toast.LENGTH_SHORT).show()
        }

        val hybrid = firewallMode == FirewallMode.HYBRID
        sheetView.findViewById<View>(R.id.hail_fw_radioMode).visibility = if (hybrid) View.VISIBLE else View.GONE
        when (currentSortOrder) {
            SortOrder.INSTALL_TIME -> radioGroup.check(R.id.hail_fw_radioInstallTime)
            SortOrder.NAME_ASC -> radioGroup.check(R.id.hail_fw_radioNameAsc)
            SortOrder.NAME_DESC -> radioGroup.check(R.id.hail_fw_radioNameDesc)
            SortOrder.MODE -> radioGroup.check(if (hybrid) R.id.hail_fw_radioMode else R.id.hail_fw_radioNameAsc)
            SortOrder.TRACKER_COUNT -> radioGroup.check(R.id.hail_fw_radioTrackerCount)
        }

        checkboxShowSystem.isChecked = showSystemApps
        
        checkboxShowOtherProfiles.isChecked = showOtherProfiles

        checkboxShowOtherProfiles.setOnCheckedChangeListener { _, isChecked ->
            if (!isChecked && showOtherProfiles && appList.any { it.userId != 0 && it.isSelected }) {
                FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
                    .setTitle(R.string.hail_fw_show_other_profiles)
                    .setMessage(R.string.hail_fw_show_other_profiles_uncheck_confirm)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNegativeButton(android.R.string.cancel) { _, _ ->
                        checkboxShowOtherProfiles.isChecked = true
                    }
                    .setOnCancelListener {
                        checkboxShowOtherProfiles.isChecked = true
                    }
                    .show()
            }
        }

        if (isFirewallEnabled) {
            checkboxShowSystem.isEnabled = false
            checkboxShowOtherProfiles.isEnabled = false
        }

        checkboxShowSystem.setOnCheckedChangeListener { _, isChecked ->
            if (!isChecked && showSystemApps && appList.any { it.isSystem && it.isSelected }) {
                FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
                    .setTitle(R.string.hail_fw_show_system_apps)
                    .setMessage(R.string.hail_fw_show_system_apps_uncheck_confirm)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNegativeButton(android.R.string.cancel) { _, _ ->
                        checkboxShowSystem.isChecked = true
                    }
                    .setOnCancelListener {
                        checkboxShowSystem.isChecked = true
                    }
                    .show()
            }
        }

        sheetView.findViewById<MaterialButton>(R.id.hail_fw_sortCancelButton).setOnClickListener { sheet.dismiss() }

        var pendingApply: (() -> Unit)? = null
        sheet.setOnDismissListener {
            scanStatusJob.cancel()
            val action = pendingApply
            pendingApply = null
            action?.invoke()
        }

        sheetView.findViewById<MaterialButton>(R.id.hail_fw_trackerDisplaySettings).setOnClickListener {
            pendingApply = {
                TrackerDisplaySettings.show(firewallContext) {
                    if (appListAdapterRef.isInitialized) {
                        appListAdapter.refreshTrackerLabels()
                        TrackerRepository.requestAll(requireContext(), appList.map { it.packageName to it.userId })
                    }
                }
            }
            sheet.dismiss()
        }
        sheetView.findViewById<MaterialButton>(R.id.hail_fw_selectTrackerApps).apply {
            isEnabled = !isFirewallProcessRunning && (!isFirewallEnabled || firewallMode.allowsDynamicSelection())
            setOnClickListener {
                pendingApply = {
                    setTrackerFilter(pendingTrackerFilter)
                    sortAndFilterApps(preserveScrollPosition = true)
                    showBulkSelectDialog(select = true, trackerOnly = true)
                }
                sheet.dismiss()
            }
        }

        sheetView.findViewById<MaterialButton>(R.id.hail_fw_sortApplyButton).setOnClickListener {
            pendingApply = {
                val newSortOrder = when (radioGroup.checkedRadioButtonId) {
                    R.id.hail_fw_radioInstallTime -> SortOrder.INSTALL_TIME
                    R.id.hail_fw_radioNameAsc -> SortOrder.NAME_ASC
                    R.id.hail_fw_radioNameDesc -> SortOrder.NAME_DESC
                    R.id.hail_fw_radioMode -> SortOrder.MODE
                    R.id.hail_fw_radioTrackerCount -> SortOrder.TRACKER_COUNT
                    else -> currentSortOrder
                }

                val sortChanged = newSortOrder != currentSortOrder
                val trackerFilterChanged = pendingTrackerFilter != currentTrackerFilter
                setTrackerFilter(pendingTrackerFilter)
                if (sortChanged) {
                    currentSortOrder = newSortOrder
                    sharedPreferences.edit().putString(KEY_SORT_ORDER, currentSortOrder.name).apply()
                }

                val newShowSystem = checkboxShowSystem.isChecked
                val showSystemChanged = newShowSystem != showSystemApps
                if (showSystemChanged) {
                    applyShowSystemAppsChange(newShowSystem)
                    sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true, instant = true)
                } else if (sortChanged || trackerFilterChanged) {
                    sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true, animate = true)
                }

                val newShowOtherProfiles = checkboxShowOtherProfiles.isChecked
                if (newShowOtherProfiles != showOtherProfiles) {
                    applyShowOtherProfilesChange(newShowOtherProfiles)
                    loadInstalledApps(showLoadingIfListEmpty = true)
                }
            }
            sheet.dismiss()
        }

        sheet.show()
    }

    private fun applyShowSystemAppsChange(newValue: Boolean) {
        showSystemApps = newValue
        sharedPreferences.edit().putBoolean(KEY_SHOW_SYSTEM_APPS, showSystemApps).apply()
        reconcileActiveProfile()

        if (!showSystemApps) {
            val hadSelection = appList.any { it.isSystem && it.isSelected }
            for (i in appList.indices) {
                if (appList[i].isSystem && appList[i].isSelected) {
                    appList[i] = appList[i].copy(isSelected = false)
                }
            }
            if (hadSelection) {
                saveSelectedApps()
                updateSelectedCount()
            }
        }
        FirewallUtils.reapply(firewallContext, sharedPreferences)

        updateCategoryChips()
    }

    private fun applyShowOtherProfilesChange(newValue: Boolean) {
        showOtherProfiles = newValue
        sharedPreferences.edit().putBoolean(KEY_SHOW_OTHER_PROFILES, showOtherProfiles).apply()
        // This explicit user change may retry immediately, including after a failed scan.
        MultiUserApps.invalidate()

        if (!showOtherProfiles) {
            val hadSelection = appList.any { it.userId != 0 && it.isSelected }
            for (i in appList.indices) {
                if (appList[i].userId != 0 && appList[i].isSelected) {
                    appList[i] = appList[i].copy(isSelected = false)
                }
            }
            if (hadSelection) {
                saveSelectedApps()
                updateSelectedCount()
            }

        }
    }

    private fun syncAppVisibilityPreferences(): Boolean {
        val prefShowSystem = sharedPreferences.getBoolean(KEY_SHOW_SYSTEM_APPS, false)
        val showSystemChanged = prefShowSystem != showSystemApps
        if (showSystemChanged) {
            applyShowSystemAppsChange(prefShowSystem)
        }

        val prefShowOtherProfiles = sharedPreferences.getBoolean(KEY_SHOW_OTHER_PROFILES, false)
        val showOtherProfilesChanged = prefShowOtherProfiles != showOtherProfiles
        if (showOtherProfilesChanged) {
            applyShowOtherProfilesChange(prefShowOtherProfiles)
        }

        val prefMoveSelectedTop = sharedPreferences.getBoolean(KEY_MOVE_SELECTED_TOP, false)
        val moveSelectedTopChanged = prefMoveSelectedTop != moveSelectedTop
        if (moveSelectedTopChanged) {
            moveSelectedTop = prefMoveSelectedTop
            updateCategoryChips()
        }

        val prefHideUnblockable = sharedPreferences.getBoolean(KEY_HIDE_UNBLOCKABLE_APPS, false)
        val prefHideNoInternet = sharedPreferences.getBoolean(KEY_HIDE_NO_INTERNET_APPS, false)
        val hideChanged = prefHideUnblockable != hideUnblockableApps || prefHideNoInternet != hideNoInternetApps
        hideUnblockableApps = prefHideUnblockable
        hideNoInternetApps = prefHideNoInternet

        if (showOtherProfilesChanged) {
            loadInstalledApps(showLoadingIfListEmpty = true)
            return true
        }
        if (showSystemChanged || moveSelectedTopChanged || hideChanged) {
            sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true, instant = true)
        }

        return false
    }

    private fun sortAndFilterApps(preserveScrollPosition: Boolean = false, scrollToTop: Boolean = false, animate: Boolean = false, smoothTransition: Boolean = false, instant: Boolean = false) {
        val turkishCollator = java.text.Collator.getInstance(java.util.Locale.forLanguageTag("tr-TR"))
        
        val byName = Comparator { o1: AppInfo, o2: AppInfo -> turkishCollator.compare(o1.appName, o2.appName) }
        val hybrid = firewallMode == FirewallMode.HYBRID
        var finalComparator: Comparator<AppInfo> = when (currentSortOrder) {
            SortOrder.NAME_ASC -> byName
            SortOrder.NAME_DESC -> byName.reversed()
            SortOrder.INSTALL_TIME -> compareByDescending<AppInfo> { it.installTime }
            SortOrder.MODE -> compareBy<AppInfo> { if (hybrid && it.isSelected) it.appFirewallMode else Int.MAX_VALUE }.then(byName)
            SortOrder.TRACKER_COUNT -> compareByDescending<AppInfo> {
                TrackerPresentation.trackerCount(trackerResults[it.key])
            }.then(byName)
        }
        val reorders = moveSelectedTop || (hybrid && currentSortOrder == SortOrder.MODE) ||
            currentSortOrder == SortOrder.TRACKER_COUNT || currentTrackerFilter != TrackerFilter.ALL

        if (moveSelectedTop) {
            finalComparator = compareByDescending<AppInfo> { it.isSelected }.then(finalComparator)
        }

        val layoutManager = recyclerView.layoutManager as LinearLayoutManager
        
        var firstVisible = RecyclerView.NO_POSITION
        var firstVisibleKey: String? = null
        var offset = 0

        if (preserveScrollPosition && reorders) {
            firstVisible = layoutManager.findFirstVisibleItemPosition()
            firstVisibleKey = appListAdapter.currentList.getOrNull(firstVisible)?.key
            offset = layoutManager.findViewByPosition(firstVisible)?.top ?: 0
        }

        val owner = viewLifecycleOwner
        val onCommit: () -> Unit = commit@{
            if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return@commit
            if (preserveScrollPosition && reorders && firstVisible != RecyclerView.NO_POSITION) {
                val anchor = appListAdapter.currentList.indexOfFirst { it.key == firstVisibleKey }
                layoutManager.scrollToPositionWithOffset(if (anchor >= 0) anchor else firstVisible.coerceAtMost(
                    (appListAdapter.itemCount - 1).coerceAtLeast(0)), offset)
            } else if (scrollToTop) {
                layoutManager.scrollToPosition(0)
            }

            updateSelectedCount()
            updateEmptyState()

            if (animate || smoothTransition) {
                val fadeInDelay = if (smoothTransition) 0L else 400L
                val fadeInDuration = if (smoothTransition) 260L else 200L
                recyclerView.postInView {
                    val targetAlpha = if (isFirewallProcessRunning) 0.5f else 1f
                    recyclerView.animate()
                        .alpha(targetAlpha)
                        .setStartDelay(fadeInDelay)
                        .setDuration(fadeInDuration)
                        .start()
                }
            }
        }
        val updateList = {
            if (instant) submitInstant(onCommit) else appListAdapter.submitList(filteredAppList.toList(), Runnable(onCommit))
        }

        if (animate || smoothTransition) {
            appList.sortWith(finalComparator)
            filterApps(currentQuery)
            val fadeOutDuration = if (smoothTransition) 180L else 200L
            recyclerView.removeCallbacks(sortFilterRunnable)
            sortFilterRunnable = Runnable { updateList() }
            recyclerView.animate().cancel()
            recyclerView.animate()
                .alpha(0f)
                .setDuration(fadeOutDuration)
                .start()
            recyclerView.postDelayed(sortFilterRunnable, fadeOutDuration)
        } else {
            appList.sortWith(finalComparator)
            filterApps(currentQuery)
            recyclerView.animate().cancel()
            val targetAlpha = if (isFirewallProcessRunning) 0.5f else 1f
            recyclerView.alpha = targetAlpha
            updateList()
        }
    }

    private fun setupFirewallToggle() {
        firewallToggle = findViewById(R.id.hail_fw_firewallToggle)
        firewallProgress = findViewById(R.id.hail_fw_firewallProgress)
        firewallProgress.visibility = android.view.View.GONE
        selectedCountText = findViewById(R.id.hail_fw_selectedCountText)

        firewallToggle.setOnCheckedChangeListener { _, isChecked ->
            if (suppressToggleListener) return@setOnCheckedChangeListener
            if (isFirewallProcessRunning) {
                setToggleChecked(isEnablingProcess)
                return@setOnCheckedChangeListener
            }
            if (isChecked) {
                profileEnableActive = profileEnableRequested
                profileEnableRequested = false
                val selectedApps = appList.filter { it.isSelected }
                val whitelistAllowPkgs = mutableListOf<String>()
                val targetAppPkgs = if (firewallMode == FirewallMode.WHITELIST) {
                    val selectedPkgs = selectedApps.map { it.key }
                    val result = WhitelistFilter.compute(firewallContext, selectedPkgs, showSystemApps)
                    whitelistAllowPkgs.addAll(result.toAllow)
                    result.toBlock
                } else {
                    selectedApps.map { it.key }
                }
                
                if (targetAppPkgs.isEmpty() && !firewallMode.allowsDynamicSelection()) {
                    Toast.makeText(firewallContext, firewallContext.getString(R.string.hail_fw_select_at_least_one_app), Toast.LENGTH_SHORT).show()
                    setToggleChecked(false)
                    return@setOnCheckedChangeListener
                }

                val requestedMode = firewallMode
                val requestedKeys = selectedApps.map { it.key }.toSet()
                if (!checkPermission {
                        if (!isFirewallProcessRunning && !loadFirewallEnabled() && firewallMode == requestedMode &&
                            appList.filter { it.isSelected }.map { it.key }.toSet() == requestedKeys) {
                            setToggleChecked(true)
                            showFirewallConfirmDialog(selectedApps, targetAppPkgs, whitelistAllowPkgs)
                        }
                    }) {
                    setToggleChecked(false)
                    return@setOnCheckedChangeListener
                }
                showFirewallConfirmDialog(selectedApps, targetAppPkgs, whitelistAllowPkgs)
            } else {
                if (!isFirewallEnabled && !ManualFirewallState.intent(sharedPreferences) &&
                    !ManualFirewallState.hasPending(sharedPreferences)) return@setOnCheckedChangeListener
                // Persist a stop request even while disconnected, so a reconnect cannot replay denies.
                applyFirewallState(false, activeFirewallPackages.toList())
            }
        }
    }

    private fun setToggleChecked(checked: Boolean) {
        suppressToggleListener = true
        firewallToggle.isChecked = checked
        suppressToggleListener = false
    }

    private var defaultThumbIconSize: Int? = null

    private fun updateFirewallToggleThumbIcon() {
        if (!firewallToggleRef.isInitialized) return

        val workingMode = WorkingMode.fromName(
            sharedPreferences.getString(KEY_WORKING_MODE, WorkingMode.SHIZUKU.name)
        )
        firewallToggle.setThumbIconResource(workingMode.icon)
        val defaultSize = defaultThumbIconSize ?: firewallToggle.thumbIconSize.also { defaultThumbIconSize = it }
        firewallToggle.thumbIconSize = if (workingMode == WorkingMode.SHIZUKU) (28 * firewallContext.resources.displayMetrics.density).toInt() else defaultSize
    }

    private fun showLadbDaemonDialog(onProceed: () -> Unit): Boolean {
        val daemonManager = PersistentDaemonManager(firewallContext)
        if (daemonManager.isDaemonRunning()) {
            onProceed()
            return true
        }
        FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setTitle(firewallContext.getString(R.string.hail_fw_working_mode_ladb))
            .setMessage(firewallContext.getString(R.string.hail_fw_daemon_not_running))
            .setPositiveButton(firewallContext.getString(R.string.hail_fw_open_daemon_setup)) { _, _ ->
                try { startActivity(Intent(firewallContext, com.aistra.hail.firewall.LadbSetupActivity::class.java)) } catch (_: Exception) {}
            }
            .setNegativeButton(firewallContext.getString(R.string.hail_fw_cancel), null)
            .show()
        return false
    }

    private fun showShizukuNotRunningDialog() {
        FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setTitle(firewallContext.getString(R.string.hail_fw_shizuku_not_running_title))
            .setMessage(firewallContext.getString(R.string.hail_fw_shizuku_not_running_message))
            .setPositiveButton(firewallContext.getString(R.string.hail_fw_open_shizuku)) { _, _ ->
                ShizukuPackageResolver.launch(firewallContext)
            }
            .setNegativeButton(firewallContext.getString(R.string.hail_fw_cancel), null)
            .show()
    }

    private fun showFirewallConfirmDialog(selectedApps: List<AppInfo>, blockPkgs: List<String> = selectedApps.map { it.key }, whitelistAllowApps: List<String> = emptyList()) {
        applyFirewallState(true, blockPkgs, whitelistAllowApps)
    }

    private fun sizeAppList(recycler: RecyclerView, count: Int) {
        val displayMetrics = firewallContext.resources.displayMetrics
        val maxHeight = (displayMetrics.heightPixels * 0.4).toInt()
        val lp = recycler.layoutParams
        lp.height = if ((72 * displayMetrics.density).toInt() * count > maxHeight) maxHeight else ViewGroup.LayoutParams.WRAP_CONTENT
        recycler.layoutParams = lp
        recycler.isNestedScrollingEnabled = false
    }

    private fun startTour() {
        CoachMarks.show(requireActivity(), viewLifecycleOwner, listOfNotNull(
            CoachMarks.Step({ firewallToggle }, firewallContext.getString(R.string.hail_fw_welcome_title), firewallContext.getString(R.string.hail_fw_welcome_message), onShow = {
                firewallProgressFader.set(true)
                firewallProgress.postDelayedInView({ firewallProgressFader.set(false) }, TOUR_PROGRESS_MS)
            }),
            CoachMarks.Step(
                { selectedCountText.parent as View },
                firewallContext.getString(R.string.hail_fw_select_all),
                firewallContext.getString(R.string.hail_fw_double_tap_or_long_press),
                onShow = ::demoSelection
            ),
            CoachMarks.Step(
                { recyclerView.getChildAt(0)?.findViewById(R.id.hail_fw_appSwitch) },
                firewallContext.getString(R.string.hail_fw_block_mode_tour_title),
                firewallContext.getString(R.string.hail_fw_block_mode_tour_message)
            ).takeIf { PerUidFirewall.supportsMobileOnly(firewallContext) },
            CoachMarks.Step({ recyclerView.getChildAt(0) }, firewallContext.getString(R.string.hail_fw_favorites_title), firewallContext.getString(R.string.hail_fw_favorites_message)),
            CoachMarks.Step(
                { findViewById(R.id.hail_fw_settingsButton) },
                firewallContext.getString(R.string.hail_fw_settings_title),
                firewallContext.getString(R.string.hail_fw_settings_category_backend_title) + "\n" + firewallContext.getString(R.string.hail_fw_settings_category_firewall_title)
            )
        ), themedContext = firewallContext)
    }

    private fun demoSelection() {
        val base = appList.count { it.isSelected }
        val total = minOf(TOUR_DEMO_APPS, recyclerView.adapter?.itemCount ?: 0)
        val on = ColorStateList.valueOf(MaterialColors.getColor(recyclerView, android.R.attr.colorPrimary))
        val off = ColorStateList.valueOf(MaterialColors.getColor(recyclerView, com.google.android.material.R.attr.colorOnSurfaceVariant))
        repeat(total) { i ->
            val switch = recyclerView.getChildAt(i)?.findViewById<ImageView>(R.id.hail_fw_appSwitch)
            recyclerView.postDelayedInView({ playTick(switch, R.drawable.hail_fw_avd_slash_draw, on, base + i + 1) }, TOUR_DEMO_MS * (i + 1))
            recyclerView.postDelayedInView({ playTick(switch, R.drawable.hail_fw_avd_slash_erase, off, base + total - i - 1) }, TOUR_DEMO_MS * (total + i) + TOUR_DEMO_HOLD_MS)
        }
        recyclerView.postDelayedInView({ recyclerView.adapter?.notifyItemRangeChanged(0, total) }, TOUR_DEMO_MS * total * 2 + TOUR_DEMO_HOLD_MS * 2)
    }

    private fun playTick(switch: ImageView?, drawable: Int, tint: ColorStateList, count: Int) {
        switch?.setImageResource(drawable)
        switch?.imageTintList = tint
        (switch?.drawable as? android.graphics.drawable.Animatable)?.start()
        morphSelectedCount(count)
    }

    private fun showChangelogDialogIfNeeded() {
        val id = changelogId(firewallContext)
        if (sharedPreferences.getString(KEY_LAST_SEEN_CHANGELOG, null) == id) return
        sharedPreferences.edit().putString(KEY_LAST_SEEN_CHANGELOG, id).apply()

        FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setTitle(firewallContext.getString(R.string.hail_fw_changelog_title, UpdateChecker.installedVersionLabel(firewallContext)))
            .setMessage(firewallContext.getString(R.string.hail_fw_changelog_message))
            .setPositiveButton(R.string.hail_fw_ok, null)
            .show()
    }

    private fun syncSelectionFromState(state: com.aistra.hail.firewall.repo.FirewallState) {
        if (isFirewallProcessRunning) return

        val stateMode = FirewallMode.fromName(state.firewallMode)
        var structureChanged = false

        if (firewallMode != stateMode) {
            firewallMode = stateMode
            appListAdapter.setMode(stateMode)
            structureChanged = true
        }
        if (showSystemApps != state.showSystemApps) {
            showSystemApps = state.showSystemApps
            structureChanged = true
        }

        val modes = try { JSONObject(state.appModesJson) } catch (e: Exception) { JSONObject() }
        var selectionChanged = false
        for (i in appList.indices) {
            val info = appList[i]
            val selected = state.selectedApps.contains(info.key)
            val mode = modes.optInt(info.key, 0)
            if (info.isSelected != selected || info.appFirewallMode != mode) {
                appList[i] = info.copy(isSelected = selected, appFirewallMode = mode)
                selectionChanged = true
            }
        }

        if (!selectionChanged && !structureChanged) return

        updateProfileButtonIcon()
        profilesBottomSheet?.notifyActivated(state.activeProfileId)
        updateCategoryChips()
        sortAndFilterApps(preserveScrollPosition = true)
    }

    private fun updateSelectedCount() {
        val count = appList.count { it.isSelected }
        morphSelectedCount(count)

        if (firewallToggleRef.isInitialized) {
            firewallToggle.isEnabled = isFirewallEnabled || count > 0 || firewallMode.allowsDynamicSelection()
        }
        
        updateInteractiveViews()
    }

    private fun morphSelectedCount(count: Int) {
        val ring = findViewById<CircularProgressIndicator>(R.id.hail_fw_selectedCountRing)
        ring.max = appList.count { it.isSelectableIn(firewallMode == FirewallMode.WHITELIST) && (showSystemApps || !it.isSystem || it.isSelected) }.coerceAtLeast(1)
        ring.setProgressCompat(count, true)
        val from = selectedCountText.text.toString().toIntOrNull() ?: count
        if (from == count) return
        selectedCountAnimator?.cancel()
        val view = selectedCountText
        view.text = count.toString()
        if (view.width == 0) return
        fun digits(value: Int) = Path().also {
            val text = value.toString()
            val metrics = view.paint.fontMetrics
            view.paint.getTextPath(text, 0, text.length, (view.width - view.paint.measureText(text)) / 2f, (view.height - metrics.ascent - metrics.descent) / 2f, it)
        }
        val colors = view.textColors
        val morph = MorphIconDrawable(digits(from), digits(count), view.width.toFloat(), view.width).apply { setTintList(colors) }
        view.foreground = morph
        view.setTextColor(Color.TRANSPARENT)
        selectedCountAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = androidx.interpolator.view.animation.FastOutSlowInInterpolator()
            addUpdateListener { morph.progress = it.animatedValue as Float }
            doOnEnd {
                view.foreground = null
                view.setTextColor(colors)
            }
            start()
        }
        selectedCountText.scaleX = 0.85f
        selectedCountText.scaleY = 0.85f
        selectedCountText.animate().scaleX(1f).scaleY(1f).setDuration(150L)
            .setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
    }

    private fun updateInteractiveViews() {
        val dimmed = listDimmed
        if (selectedCountTextRef.isInitialized) {
            selectedCountText.isEnabled = !dimmed
            (selectedCountText.parent as View).alpha = if (dimmed) 0.4f else 1.0f
        }
        if (firewallToggleRef.isInitialized) {
            firewallToggle.isClickable = !isFirewallProcessRunning
            firewallToggle.isEnabled = (!nativeBackendUnavailable() || isFirewallEnabled) &&
                (isFirewallEnabled || appList.any { it.isSelected } || firewallMode.allowsDynamicSelection())
        }
    }

    private var appLoadJob: kotlinx.coroutines.Job? = null

    @SuppressLint("NotifyDataSetChanged")
    private fun loadInstalledApps(showLoadingIfListEmpty: Boolean = false, forceProfileRefresh: Boolean = false) {
        appLoadJob?.cancel()
        appLoadJob = viewLifecycleOwner.lifecycleScope.launch {
            if (showLoadingIfListEmpty && appList.isEmpty()) {
                setAppListLoadingVisible(true)
            } else {
                appListRefreshFader.set(true)
            }

            if (!MultiUserApps.isEnabled(firewallContext)) {
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    MultiUserApps.snapshot(firewallContext, forceRefresh = forceProfileRefresh)
                }
            }

            val result = withContext(Dispatchers.IO) {
                val pm = requireContext().packageManager
                val rememberDisabled = sharedPreferences.getBoolean(KEY_REMEMBER_DISABLED_APPS, true)
                val queryFlags = if (rememberDisabled) {
                    PackageManager.GET_PERMISSIONS or
                        PackageManager.MATCH_DISABLED_COMPONENTS or
                        PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
                } else {
                    PackageManager.GET_PERMISSIONS
                }
                val packages = pm.getInstalledPackages(queryFlags)

                val snapshotDeferred = async {
                    if (MultiUserApps.isEnabled(firewallContext))
                        MultiUserApps.snapshot(firewallContext, forceRefresh = forceProfileRefresh) else MultiUserApps.Snapshot.EMPTY
                }
                val favoritePackages = loadFavoriteApps()
                val modesStr = sharedPreferences.getString(KEY_APP_MODES, "{}")
                val modesJson = try { JSONObject(modesStr!!) } catch (e: Exception) { JSONObject() }
                
                val selectedAtStart = loadSelectedApps()
                val selfPkg = firewallContext.packageName
                val chunkSize = 50
                val chunks = packages.chunked(chunkSize)
                val results = chunks.map { chunk ->
                    async(Dispatchers.Default) {
                        val chunkResult = mutableListOf<AppInfo>()
                        for (packageInfo in chunk) {
                            val appInfo = packageInfo.applicationInfo ?: continue
                            val isSystemApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

                            if (!appInfo.enabled && !rememberDisabled) continue

                            val packageName = packageInfo.packageName

                            if (ShizukuPackageResolver.isShizukuPackage(firewallContext, packageName)) continue
                            if (packageName == selfPkg) continue

                            val appName = appInfo.loadLabel(pm).toString()
                            val isSelected = selectedAtStart.contains(packageName)
                            val isFavorite = favoritePackages.contains(packageName)
                            val installTime = packageInfo.firstInstallTime
                            val appMode = modesJson.optInt(packageName, 0)

                            val hasInternet = packageInfo.requestedPermissions?.contains(Manifest.permission.INTERNET) == true
                            chunkResult.add(AppInfo(appName, packageName, isSelected, isSystemApp, isFavorite, installTime, appMode, uid = appInfo.uid, hasInternet = hasInternet))
                        }
                        chunkResult
                    }
                }.awaitAll().flatten()
                val secondarySnapshot = snapshotDeferred.await()

                val installedPackageNames = packages.mapTo(HashSet(packages.size)) { it.packageName }
                secondarySnapshot.apps.forEach { installedPackageNames.add(it.key) }

                val secondaryScanUsable = secondarySnapshot.apps.isNotEmpty()
                val isKnown = { key: String ->
                    installedPackageNames.contains(key) ||
                        (AppKey.isSecondary(key) && !secondaryScanUsable)
                }

                val savedSelected = com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit {
                    val savedSelected = loadSelectedApps().toMutableSet()
                    val selectedToRemove = if (rememberDisabled) emptyList() else savedSelected.filterNot(isKnown)
                    var selectedChanged = false
                    if (savedSelected.remove(selfPkg)) selectedChanged = true
                    if (selectedToRemove.isNotEmpty()) {
                        savedSelected.removeAll(selectedToRemove.toSet())
                        selectedChanged = true
                    }
                    if (selectedChanged) {
                        sharedPreferences.edit()
                            .putStringSet(KEY_SELECTED_APPS, savedSelected)
                            .putInt(KEY_SELECTED_COUNT, savedSelected.size)
                            .apply()
                    }
                    savedSelected
                }


                val internetPackages = packages.asSequence()
                    .filter { it.requestedPermissions?.contains(Manifest.permission.INTERNET) == true }
                    .mapTo(HashSet()) { it.packageName }
                val primaryPackageNames = packages.mapTo(HashSet(packages.size)) { it.packageName }

                val secondaryApps = buildSecondaryAppList(
                    snapshot = secondarySnapshot,
                    primaryApps = results,
                    internetPackages = internetPackages,
                    primaryPackageNames = primaryPackageNames,
                    savedSelected = savedSelected,
                    favoritePackages = favoritePackages,
                    modesJson = modesJson
                )

                Pair(results + secondaryApps, isKnown)
            }

            val builtList = result.first
            val isKnownKey = result.second

            var appsWereRemoved = false
            if (!isFirewallProcessRunning) {
                val currentActive = loadActivePackages().toMutableSet()
                val activeToRemove = currentActive.filterNot(isKnownKey)
                appsWereRemoved = activeToRemove.isNotEmpty()
                if (appsWereRemoved) {
                    currentActive.removeAll(activeToRemove.toSet())
                    saveActivePackages(currentActive)
                }
                activeFirewallPackages.clear()
                activeFirewallPackages.addAll(currentActive)
            }

            if (isFirewallEnabled && !isFirewallProcessRunning && activeFirewallPackages.isEmpty() && !firewallMode.allowsDynamicSelection()) {
                isFirewallEnabled = false
                saveFirewallEnabled(false)
                setToggleChecked(false)
                applyListInteractionState()
                
                if (appsWereRemoved) {
                    Toast.makeText(firewallContext, firewallContext.getString(R.string.hail_fw_firewall_disabled_active_uninstalled), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(firewallContext, firewallContext.getString(R.string.hail_fw_firewall_disabled_no_apps), Toast.LENGTH_SHORT).show()
                }
            }

            if (appList != builtList) {
                appList.clear()
                appList.addAll(builtList)
                dropUnsupportedSelections()
                sortAndFilterApps(preserveScrollPosition = false, scrollToTop = !recyclerView.canScrollVertically(-1))
            }
            TrackerRepository.requestAll(requireContext(), builtList.map { it.packageName to it.userId })
            updateCategoryChips()

            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) { saveAppsCache(builtList) }

            appListRefreshFader.set(false)
            if (isAppListLoadingVisible) {
                setAppListLoadingVisible(false)
            }
            
            updateSelectedCount()
        }
    }

    private fun buildSecondaryAppList(
        snapshot: MultiUserApps.Snapshot,
        primaryApps: List<AppInfo>,
        internetPackages: Set<String>,
        primaryPackageNames: Set<String>,
        savedSelected: Set<String>,
        favoritePackages: Set<String>,
        modesJson: JSONObject
    ): List<AppInfo> {
        if (snapshot.apps.isEmpty()) return emptyList()
        val primaryByPackage = primaryApps.associateBy { it.packageName }

        return snapshot.apps.map { app ->
            val base = primaryByPackage[app.packageName]
            val key = app.key
            AppInfo(
                appName = base?.appName
                    ?: CrossUserAppInfo.label(firewallContext, app.packageName, app.userId)
                    ?: app.packageName,
                packageName = app.packageName,
                isSelected = savedSelected.contains(key),
                isSystem = app.isSystem,
                isFavorite = favoritePackages.contains(key),
                installTime = base?.installTime ?: 0L,
                appFirewallMode = modesJson.optInt(key, 0),
                userId = app.userId,
                uid = app.uid,
                hasInternet = app.packageName in internetPackages || app.packageName !in primaryPackageNames
            )
        }
    }

    private fun restoreAppListFromCache(): Boolean {
        val json = sharedPreferences.getString(KEY_APPS_CACHE_JSON, null) ?: return false
        val selectedPackages = loadSelectedApps()
        val favoritePackages = loadFavoriteApps()
        val modesStr = sharedPreferences.getString(KEY_APP_MODES, "{}")
        val modesJson = try { JSONObject(modesStr!!) } catch (e: Exception) { JSONObject() }

        val cachedList = try {
            val arr = JSONArray(json)
            val parsed = mutableListOf<AppInfo>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val packageName = obj.optString("packageName")
                if (packageName.isBlank()) continue
                val userId = obj.optInt("userId", 0)
                val key = AppKey.of(userId, packageName)

                parsed.add(
                    AppInfo(
                        appName = obj.optString("appName", packageName),
                        packageName = packageName,
                        isSelected = selectedPackages.contains(key),
                        isSystem = obj.optBoolean("isSystem", false),
                        isFavorite = favoritePackages.contains(key),
                        installTime = obj.optLong("installTime", 0L),
                        appFirewallMode = modesJson.optInt(key, 0),
                        userId = userId,
                        uid = obj.optInt("uid", -1),
                        hasInternet = obj.optBoolean("hasInternet", true)
                    )
                )
            }
            parsed
        } catch (_: Exception) {
            emptyList()
        }

        if (cachedList.isEmpty()) return false

        appList.clear()
        appList.addAll(cachedList)
        dropUnsupportedSelections()
        updateCategoryChips()
        sortAndFilterApps(preserveScrollPosition = false)
        return true
    }

    private fun saveAppsCache(apps: List<AppInfo>) {
        val arr = JSONArray()
        apps.forEach { app ->
            arr.put(
                JSONObject().apply {
                    put("appName", app.appName)
                    put("packageName", app.packageName)
                    put("isSystem", app.isSystem)
                    put("installTime", app.installTime)
                    put("appFirewallMode", app.appFirewallMode)
                    put("userId", app.userId)
                    put("uid", app.uid)
                    put("hasInternet", app.hasInternet)
                }
            )
        }
        sharedPreferences.edit().putString(KEY_APPS_CACHE_JSON, arr.toString()).apply()
    }

    private inner class DelayedFader(private val view: View) {
        private var shownAt = 0L

        private val showRunnable = Runnable {
            shownAt = SystemClock.uptimeMillis()
            fadeVisibility(view, true)
        }

        private val hideRunnable = Runnable { fadeVisibility(view, false) }

        fun dispose() {
            view.removeCallbacks(showRunnable)
            view.removeCallbacks(hideRunnable)
            view.animate().cancel()
        }

        fun set(visible: Boolean) {
            view.removeCallbacks(showRunnable)
            view.removeCallbacks(hideRunnable)
            if (visible) {
                if (view.visibility == View.VISIBLE) return
                view.postDelayed(showRunnable, PROGRESS_SHOW_DELAY_MS)
                return
            }
            if (view.visibility != View.VISIBLE) return
            val remaining = PROGRESS_MIN_VISIBLE_MS - (SystemClock.uptimeMillis() - shownAt)
            if (remaining <= 0L) {
                fadeVisibility(view, false)
            } else {
                view.postDelayed(hideRunnable, remaining)
            }
        }
    }

    private val firewallProgressFaderRef = viewReference<DelayedFader>()
    private var firewallProgressFader by firewallProgressFaderRef

    private val appListLoadingFaderRef = viewReference<DelayedFader>()
    private var appListLoadingFader by appListLoadingFaderRef

    private val appListRefreshFaderRef = viewReference<DelayedFader>()
    private var appListRefreshFader by appListRefreshFaderRef

    private fun fadeVisibility(view: View, visible: Boolean) {
        view.animate().cancel()
        if (visible) {
            if (view.visibility != View.VISIBLE) {
                view.alpha = 0f
                view.scaleX = 0.7f
                view.scaleY = 0.7f
                view.visibility = View.VISIBLE
            }
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(FADE_IN_DURATION_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
            return
        }
        if (view.visibility != View.VISIBLE) {
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        view.animate()
            .alpha(0f)
            .scaleX(0.7f)
            .scaleY(0.7f)
            .setDuration(FADE_OUT_DURATION_MS)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
                view.scaleX = 1f
                view.scaleY = 1f
            }
            .start()
    }

    private fun setAppListLoadingVisible(visible: Boolean) {
        if (!appListLoadingContainerRef.isInitialized) return
        if (visible == isAppListLoadingVisible) return

        isAppListLoadingVisible = visible
        appListLoadingFader.set(visible)
        updateEmptyState()
    }

    private fun refreshBackendBanner() {
        // A slow availability check must not overwrite a newer helper/lease failure.
        backendBannerJob?.cancel()
        backendBannerJob = null
        if (!backendBannerRef.isInitialized) return
        val protectionError = sharedPreferences.getString(ForegroundDetectionService.KEY_PROTECTION_ERROR, "")
            .orEmpty().trim()
        if (protectionError.isNotEmpty()) {
            backendBanner.visibility = View.VISIBLE
            backendBannerMessage.text = firewallContext.getString(
                R.string.hail_fw_foreground_protection_interrupted_details, protectionError.take(600))
            val shizuku = currentWorkingMode() == WorkingMode.SHIZUKU
            backendBannerAction.setText(if (shizuku) R.string.hail_fw_connect_hail_shizuku else R.string.hail_fw_backend_banner_action)
            backendBannerAction.setOnClickListener { openBackendSetup() }
            backendBannerOpenShizuku.visibility = if (shizuku) View.VISIBLE else View.GONE
            return
        }
        if (nativeBackendUnavailable()) {
            backendBanner.visibility = View.VISIBLE
            backendBannerMessage.setText(R.string.hail_fw_android11_unsupported_message)
            backendBannerAction.setText(R.string.hail_fw_backend_banner_action)
            backendBannerAction.setOnClickListener {
                settingsLauncher.launch(Intent(firewallContext, BackendSettingsActivity::class.java))
            }
            backendBannerOpenShizuku.visibility = View.GONE
            return
        }
        backendBannerAction.setOnClickListener { openBackendSetup() }

        backendBannerJob = viewLifecycleOwner.lifecycleScope.launch {
            val ready = withContext(Dispatchers.IO) {
                try {
                    com.aistra.hail.firewall.utils.FirewallUtils.checkBackendReady(firewallContext, showToast = false)
                } catch (_: Throwable) {
                    false
                }
            }
            if (!backendBannerRef.isInitialized) return@launch

            backendBanner.visibility = if (ready) View.GONE else View.VISIBLE
            if (ready) return@launch

            val mode = currentWorkingMode()
            backendBannerMessage.setText(
                when (mode) {
                    WorkingMode.LADB -> R.string.hail_fw_backend_banner_message_ladb
                    WorkingMode.ROOT -> R.string.hail_fw_backend_banner_message_root
                    else -> R.string.hail_fw_backend_banner_message_shizuku
                }
            )
            val shizuku = mode == WorkingMode.SHIZUKU
            backendBannerAction.setText(if (shizuku) R.string.hail_fw_connect_hail_shizuku else R.string.hail_fw_backend_banner_action)
            backendBannerOpenShizuku.visibility = if (shizuku) View.VISIBLE else View.GONE
        }
    }

    private fun nativeBackendUnavailable(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU

    private fun currentWorkingMode(): WorkingMode =
        WorkingMode.fromName(sharedPreferences.getString(KEY_WORKING_MODE, WorkingMode.SHIZUKU.name))

    private fun openBackendSetup() {
        val intent = when (currentWorkingMode()) {
            WorkingMode.LADB -> Intent(firewallContext, com.aistra.hail.firewall.LadbSetupActivity::class.java)
            else -> Intent(firewallContext, BackendSettingsActivity::class.java)
        }
        try { startActivity(intent) } catch (_: Exception) { }
    }

    private fun updateEmptyState() {
        if (!appListEmptyContainerRef.isInitialized) return

        val show = filteredAppList.isEmpty() && !isAppListLoadingVisible
        fadeVisibility(appListEmptyContainer, show)
        if (!show) return

        val searching = currentQuery.isNotEmpty()
        if (currentTrackerFilter != TrackerFilter.ALL) {
            appListEmptyTitle.setText(R.string.hail_fw_privacy_filter_empty_title)
            appListEmptyMessage.setText(R.string.hail_fw_privacy_filter_empty_message)
            appListEmptyMessage.visibility = View.VISIBLE
            appListEmptyAction.setText(R.string.hail_fw_privacy_clear_filter)
            appListEmptyAction.visibility = View.VISIBLE
            appListEmptyAction.setOnClickListener {
                setTrackerFilter(TrackerFilter.ALL)
                sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true)
            }
            return
        }
        val favorites = !searching && currentCategory == Category.FAVORITES
        val offerSystemApps = !searching && !favorites && !showSystemApps && currentCategory != Category.SYSTEM

        appListEmptyTitle.setText(
            if (searching) R.string.hail_fw_empty_app_list_search_title else R.string.hail_fw_empty_app_list_title
        )
        appListEmptyMessage.setText(
            when {
                searching -> R.string.hail_fw_empty_app_list_search_message
                favorites -> R.string.hail_fw_favorites_message
                else -> R.string.hail_fw_empty_app_list_message
            }
        )
        appListEmptyMessage.visibility = if (searching || favorites || offerSystemApps) View.VISIBLE else View.GONE
        appListEmptyAction.setText(R.string.hail_fw_empty_app_list_action)
        appListEmptyAction.setOnClickListener { enableShowSystemAppsFromEmptyState() }
        appListEmptyAction.visibility = if (offerSystemApps) View.VISIBLE else View.GONE
    }

    private fun enableShowSystemAppsFromEmptyState() {
        if (showSystemApps) return
        applyShowSystemAppsChange(true)
        sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true, instant = true)
    }

    private fun dropUnsupportedSelections() {
        val dropped = mutableSetOf<String>()
        appList.forEachIndexed { index, app ->
            if (app.isSelected && !app.isSelectable) {
                appList[index] = app.copy(isSelected = false)
                dropped.add(app.key)
            }
        }
        if (dropped.isEmpty()) return
        com.aistra.hail.firewall.profiles.ProfilesStore.dropPackages(firewallContext, dropped)
        saveSelectedApps()
        updateSelectedCount()
    }

    private fun saveSelectedApps(changedKeys: Set<String>? = null) {
        val selectedInList = appList
            .filter { it.isSelected && !ShizukuPackageResolver.isShizukuPackage(firewallContext, it.packageName) }
            .map { it.key }
            .toSet()
        com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit {
            val oldSelection = loadSelectedApps()
            // A background tracker rule may have selected another app since the last UI snapshot.
            // User actions update only their targets, retaining unrelated freshly persisted rules.
            val selectedPackages = if (changedKeys == null) selectedInList
                else AppSelectionEdits.merge(loadSelectedApps(), selectedInList, changedKeys)
            com.aistra.hail.firewall.utils.TimedFirewallPauses.cancelForExplicitEdit(requireContext(),
                changedKeys ?: ((oldSelection - selectedPackages) + (selectedPackages - oldSelection)))
            if (changedKeys != null) {
                appList.replaceAll { app ->
                    if (app.key !in changedKeys && app.isSelected != (app.key in selectedPackages)) {
                        app.copy(isSelected = app.key in selectedPackages)
                    } else app
                }
            }

            val modesJson = try { JSONObject(sharedPreferences.getString(KEY_APP_MODES, "{}") ?: "{}") }
                catch (_: Exception) { JSONObject() }
            appList.forEach {
                if (it.appFirewallMode != 0) modesJson.put(it.key, it.appFirewallMode) else modesJson.remove(it.key)
            }
            
            sharedPreferences.edit()
                .putStringSet(KEY_SELECTED_APPS, selectedPackages)
                .putInt(KEY_SELECTED_COUNT, selectedPackages.size)
                .putString(KEY_APP_MODES, modesJson.toString())
                .apply()
        }

        reconcileActiveProfile()
    }

    private fun reconcileActiveProfile() {
        val activeId = com.aistra.hail.firewall.profiles.ProfilesStore.activeProfileId(firewallContext) ?: return
        val profile = com.aistra.hail.firewall.profiles.ProfilesStore.getById(firewallContext, activeId)
        if (profile == null) {
            com.aistra.hail.firewall.profiles.ProfilesStore.setActiveProfileId(firewallContext, null)
            updateProfileButtonIcon()
            com.aistra.hail.firewall.utils.FirewallUtils.notifyProfileSurfaces(firewallContext)
            return
        }
        val matches = com.aistra.hail.firewall.profiles.ProfilesStore.matches(
            profile,
            com.aistra.hail.firewall.profiles.ProfilesStore.captureCurrent(firewallContext)
        )
        if (!matches) {
            com.aistra.hail.firewall.profiles.ProfilesStore.setActiveProfileId(firewallContext, null)
            updateProfileButtonIcon()
            com.aistra.hail.firewall.utils.FirewallUtils.notifyProfileSurfaces(firewallContext)
        }
    }

    private fun loadSelectedApps(): Set<String> {
        return sharedPreferences.getStringSet(KEY_SELECTED_APPS, emptySet()) ?: emptySet()
    }

    private fun saveFirewallEnabled(enabled: Boolean) = FirewallUtils.saveFirewallEnabled(firewallContext, sharedPreferences, enabled)

    private fun loadFirewallEnabled(): Boolean = FirewallUtils.loadFirewallEnabled(sharedPreferences)

    private fun saveActivePackages(packages: Set<String>) = FirewallUtils.saveActivePackages(sharedPreferences, packages.toSet())

    private fun loadActivePackages(): Set<String> = FirewallUtils.loadActivePackages(sharedPreferences)

    private fun applyFirewallState(enable: Boolean, packageNames: List<String>, whitelistAllowApps: List<String> = emptyList()) {
        if (enable && packageNames.isEmpty() && !firewallMode.allowsDynamicSelection()) return
        isEnablingProcess = enable
        val operation = FirewallOperations.toggle(requireContext(), enable)
        viewLifecycleOwner.lifecycleScope.launch {
            if (enable && firewallMode.requiresForegroundDetection()) warnIfForegroundDetectionUnavailable()
            val result = operation.await()
            isFirewallEnabled = loadFirewallEnabled()
            activeFirewallPackages.clear()
            activeFirewallPackages.addAll(loadActivePackages())
            setToggleChecked(ManualFirewallState.intent(sharedPreferences))
            if (!isFirewallEnabled) profileEnableActive = false
            showOperationResult(result)
        }
    }

    private suspend fun updateProtectionStatus(state: com.aistra.hail.firewall.repo.FirewallState) {
        val snapshot = com.aistra.hail.firewall.utils.ProtectionSnapshots.capture(requireContext())
        appListAdapter.setProtectionSnapshot(snapshot)
        val label = findViewById<TextView>(R.id.hail_fw_protectionStatus)
        ProtectionPresentation.bindSummary(label, snapshot) {
            ProtectionDetailsDialog.showSummary(firewallContext, viewLifecycleOwner)
        }
        label.setOnLongClickListener { showLatestProtectionReport(); true }
        if (firewallToggleRef.isInitialized) firewallToggle.contentDescription = label.text
    }

    private fun showLatestProtectionReport() {
        val report = sharedPreferences.getString(ManualFirewallState.KEY_LAST_REPORT, null)
            ?: getString(R.string.hail_fw_status_report_unavailable)
        val builder = FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setTitle(R.string.hail_fw_operation_report_title)
            .setMessage(report)
            .setNegativeButton(android.R.string.ok, null)
            .setNeutralButton(R.string.hail_fw_copy_redacted_report) { _, _ ->
                val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Hail firewall diagnostic", report))
                Toast.makeText(firewallContext, R.string.hail_fw_operation_report_copied, Toast.LENGTH_SHORT).show()
            }
        if (ManualFirewallState.hasPending(sharedPreferences)) {
            builder.setPositiveButton(R.string.hail_fw_retry_pending_rules) { _, _ ->
                val operation = FirewallOperations.reconcile(requireContext())
                viewLifecycleOwner.lifecycleScope.launch { showOperationResult(operation.await()) }
            }
        }
        builder.show()
    }

    private suspend fun showOperationResult(result: FirewallOperationReceipt) {
        val owner = viewLifecycleOwnerLiveData.value ?: return
        if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return
        if (result.success && result.errors.isEmpty()) return
        if (sharedPreferences.getBoolean(KEY_SKIP_ERROR_DIALOG, false) && !result.canRecover) {
            val categories = com.aistra.hail.firewall.utils.FirewallFailureCategories.of(result.errors.values)
            Toast.makeText(firewallContext, categories.joinToString(", ").take(180), Toast.LENGTH_LONG).show()
            return
        }
        val failedApps = appList.filter { it.key in result.errors.keys }
        if (result.canRecover || failedApps.isEmpty() || result.errors.keys.any { it.startsWith("_") }) {
            showOperationReport(result)
        } else {
            showOperationErrorsDialog(result)
        }
    }

    private fun copyOperationReport(result: FirewallOperationReceipt) {
        val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Hail firewall diagnostic", result.diagnosticSummary()))
        Toast.makeText(firewallContext, R.string.hail_fw_operation_report_copied, Toast.LENGTH_SHORT).show()
    }

    private fun showOperationReport(result: FirewallOperationReceipt) {
        val message = buildString {
            append(result.diagnosticSummary())
            // Keep actual backend errors visible locally; exported text is strictly allowlisted.
            val detail = result.errors.values.filter { it.isNotBlank() }.distinct().joinToString("\n\n")
            if (detail.isNotEmpty()) append("\n\n").append(detail.take(1800))
            if (result.recoveryRecords) append("\n\n").append(getString(R.string.hail_fw_operation_recovery_hint))
        }
        val builder = FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setTitle(R.string.hail_fw_operation_report_title)
            .setMessage(message)
            .setNeutralButton(R.string.hail_fw_copy_redacted_report) { _, _ -> copyOperationReport(result) }
            .setNegativeButton(android.R.string.ok, null)
        if (result.canRecover) {
            builder.setPositiveButton(R.string.hail_fw_restore_owned_rules) { _, _ ->
                FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
                    .setTitle(R.string.hail_fw_restore_owned_rules)
                    .setMessage(R.string.hail_fw_restore_owned_rules_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val operation = FirewallOperations.recover(requireContext(), result.backend)
                        viewLifecycleOwner.lifecycleScope.launch {
                            val restored = operation.await()
                            isFirewallEnabled = loadFirewallEnabled()
                            activeFirewallPackages.clear()
                            activeFirewallPackages.addAll(loadActivePackages())
                            setToggleChecked(ManualFirewallState.intent(sharedPreferences))
                            if (restored.success && restored.errors.isEmpty()) {
                                Toast.makeText(firewallContext, R.string.hail_fw_owned_restore_verified, Toast.LENGTH_SHORT).show()
                            } else showOperationResult(restored)
                        }
                    }.show()
            }
        } else if (result.errors.containsKey("_backend")) {
            builder.setPositiveButton(R.string.hail_fw_operation_backend_setup) { _, _ -> openBackendSetup() }
        }
        builder.show()
    }

    private suspend fun warnIfForegroundDetectionUnavailable() {
        if (ForegroundTaskProbe.query(firewallContext) != null || ForegroundTaskProbe.isAvailable) return
        if (!isAdded || view == null || requireActivity().isFinishing) return
        FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setTitle(firewallContext.getString(R.string.hail_fw_foreground_detection_unavailable))
            .setMessage(firewallContext.getString(R.string.hail_fw_foreground_detection_unavailable_message))
            .setPositiveButton(firewallContext.getString(R.string.hail_fw_ok), null)
            .create()
            .show()
    }

    private fun applyListInteractionState() {
        val dimmed = listDimmed
        recyclerView.alpha = if (isFirewallProcessRunning) 0.5f else 1f
        recyclerView.isEnabled = true
        recyclerView.isClickable = true
        appListAdapter.setSelectionEnabled(!dimmed)
        appListAdapter.setPolicyEditingEnabled(!isFirewallProcessRunning)
        appListAdapter.setFavoriteEnabled(!(dimmed && isFirewallProcessRunning))
        updateInteractiveViews()
    }

    private fun handlePackageRemoved(pkg: String) {
        requireActivity().runOnUiThread {
            if (view == null) return@runOnUiThread
            var changed = false
            val it = appList.iterator()
            while (it.hasNext()) {
                val ai = it.next()
                if (ai.userId == 0 && ai.packageName == pkg) {
                    it.remove()
                    changed = true
                }
            }
            if (changed) {
                filteredAppList.removeAll { it.userId == 0 && it.packageName == pkg }

                val keepSelection = sharedPreferences.getBoolean(KEY_REMEMBER_DISABLED_APPS, true)

                if (!isPackageInstalledIncludingDisabled(pkg)) {
                    activeFirewallPackages.remove(pkg)
                    saveActivePackages(activeFirewallPackages)
                }

                if (!keepSelection) {
                    com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit {
                        com.aistra.hail.firewall.utils.TimedFirewallPauses.cancelForExplicitEdit(requireContext(), setOf(pkg))
                        val currentSelected = sharedPreferences.getStringSet(KEY_SELECTED_APPS, emptySet())?.toMutableSet() ?: mutableSetOf()
                        if (currentSelected.remove(pkg)) {
                            sharedPreferences.edit().apply {
                                putStringSet(KEY_SELECTED_APPS, currentSelected)
                                putInt(KEY_SELECTED_COUNT, currentSelected.size)
                                apply()
                            }
                        }
                    }
                }

                updateSelectedCount()
                sortAndFilterApps(preserveScrollPosition = false)
            }
        }
    }

    private fun isPackageInstalledIncludingDisabled(pkg: String): Boolean = try {
        requireContext().packageManager.getApplicationInfo(
            pkg,
            PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
        )
        true
    } catch (e: Exception) {
        false
    }

    private fun handlePackageAdded(pkg: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val maybeApp = withContext(Dispatchers.IO) {
                try {
                    val pm = requireContext().packageManager
                    val pi = pm.getPackageInfo(pkg, 0)
                    val ai = pi.applicationInfo ?: return@withContext null
                    if (!ai.enabled) return@withContext null
                    val isSystemApp = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val hasInternet = pm.checkPermission(Manifest.permission.INTERNET, pkg) == PackageManager.PERMISSION_GRANTED
                    val appName = pm.getApplicationLabel(ai).toString()
                    val isSelected = loadSelectedApps().contains(pkg)
                    val isFavorite = loadFavoriteApps().contains(pkg)
                    val installTime = pi.firstInstallTime
                    AppInfo(appName, pkg, isSelected, isSystemApp, isFavorite, installTime, uid = ai.uid, hasInternet = hasInternet)
                } catch (e: Exception) {
                    null
                }
            }
            maybeApp?.let { appInfo ->
                if (ShizukuPackageResolver.isShizukuPackage(firewallContext, appInfo.packageName)) return@let

                if (appList.any { it.key == appInfo.key }) return@let
                appList.add(appInfo)
                sortAndFilterApps(preserveScrollPosition = false, scrollToTop = !recyclerView.canScrollVertically(-1))
                updateSelectedCount()
            }
        }
    }

    private fun updateCategoryChips() {
        val categoryGroup = findViewById<ChipGroup?>(R.id.hail_fw_categoryChipGroup) ?: return
        val chipSystem = findViewById<Chip?>(R.id.hail_fw_chip_system)
        val chipUser = findViewById<Chip?>(R.id.hail_fw_chip_user)
        val chipSelected = findViewById<Chip?>(R.id.hail_fw_chip_selected)

        chipSystem?.visibility = if (showSystemApps) View.VISIBLE else View.GONE
        chipUser?.visibility = if (showSystemApps) View.VISIBLE else View.GONE

        chipSelected?.visibility = if (moveSelectedTop) View.GONE else View.VISIBLE

        syncProfileChips(categoryGroup)

        if (!showSystemApps && (categoryGroup.checkedChipId == R.id.hail_fw_chip_system || categoryGroup.checkedChipId == R.id.hail_fw_chip_user)) {
            categoryGroup.clearCheck()
            currentCategory = Category.NONE
            sortAndFilterApps(preserveScrollPosition = false)
        }
        if (moveSelectedTop && (categoryGroup.checkedChipId == R.id.hail_fw_chip_selected || categoryGroup.checkedChipId == R.id.hail_fw_chip_unselected)) {
            categoryGroup.clearCheck()
            currentCategory = Category.NONE
            sortAndFilterApps(preserveScrollPosition = false)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindChipMorph(chip: Chip) {
        var animator: ValueAnimator? = null
        val density = firewallContext.resources.displayMetrics.density
        fun radius(pressed: Boolean) = when {
            pressed -> 4 * density
            chip.isChecked -> chip.chipMinHeight / 2
            else -> 8 * density
        }
        var current = 0f
        fun setRadius(r: Float) {
            current = r
            chip.shapeAppearanceModel = chip.shapeAppearanceModel.withCornerSize(r)
        }
        fun morph(pressed: Boolean) {
            animator?.cancel()
            animator = ValueAnimator.ofFloat(current, radius(pressed)).apply {
                duration = 250L
                addUpdateListener { setRadius(it.animatedValue as Float) }
                start()
            }
        }
        setRadius(radius(false))
        chip.setOnCheckedChangeListener { _, _ -> morph(false) }
        chip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> morph(true)
                MotionEvent.ACTION_UP -> if (e.x !in 0f..chip.width.toFloat() || e.y !in 0f..chip.height.toFloat()) morph(false)
                MotionEvent.ACTION_CANCEL -> morph(false)
            }
            false
        }
    }

    private fun syncProfileChips(categoryGroup: ChipGroup) {
        val userIds = if (showOtherProfiles) {
            appList.asSequence()
                .map { it.userId }
                .distinct()
                .sorted()
                .toList()
                .takeIf { it.size > 1 }
                .orEmpty()
        } else {
            emptyList()
        }

        if (userIds == profileChipIds.keys.toList()) {
            profileChipIds.forEach { (userId, chipId) ->
                categoryGroup.findViewById<Chip?>(chipId)?.text =
                    MultiUserApps.userLabel(firewallContext, userId)
            }
            return
        }

        val checkedUserId = profileChipIds.entries
            .firstOrNull { it.value == categoryGroup.checkedChipId }?.key

        profileChipIds.values.forEach { chipId ->
            categoryGroup.findViewById<Chip?>(chipId)?.let { categoryGroup.removeView(it) }
        }
        profileChipIds.clear()

        userIds.forEach { userId ->
            val chip = Chip(categoryGroup.context).apply {
                id = View.generateViewId()
                isCheckable = true
                text = MultiUserApps.userLabel(firewallContext, userId)
            }
            categoryGroup.addView(chip)
            bindChipMorph(chip)
            profileChipIds[userId] = chip.id
        }

        val restoreId = checkedUserId?.let { profileChipIds[it] }
        if (restoreId != null) {
            categoryGroup.check(restoreId)
        } else if (currentCategory == Category.PROFILE) {
            categoryGroup.clearCheck()
            currentCategory = Category.NONE
            currentProfileUserId = -1
            sortAndFilterApps(preserveScrollPosition = false)
        }
    }

    private fun showOperationErrorsDialog(result: FirewallOperationReceipt) {
        val errorDetails = result.errors
        val failedPackages = errorDetails.keys.toList()
        val failedApps = appList.filter { it.key in failedPackages }
        if (failedApps.isEmpty()) {
            showOperationReport(result)
            return
        }

        if (errorDetails.values.any { ShellResult.isUnsupportedPlatform(it) }) {
            FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
                .setTitle(R.string.hail_fw_device_unsupported_title)
                .setMessage(R.string.hail_fw_device_unsupported_message)
                .setPositiveButton(R.string.hail_fw_ok, null)
                .setNeutralButton(R.string.hail_fw_details) { _, _ -> showErrorDetailsDialog(result) }
                .show()
            return
        }

        if (sharedPreferences.getBoolean(KEY_SKIP_ERROR_DIALOG, false)) {
            Toast.makeText(firewallContext, firewallContext.getString(R.string.hail_fw_operation_failed_for_apps, failedApps.size), Toast.LENGTH_SHORT).show()
            return
        }

        val dialogView = LayoutInflater.from(firewallContext).inflate(R.layout.hail_fw_dialog_firewall_confirm, null)
        val builder = FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setView(dialogView)
            .setCancelable(true)
            .setPositiveButton(firewallContext.getString(R.string.hail_fw_ok), null)

        val hasDetails = failedPackages.any { errorDetails[it]?.isNotEmpty() == true } ||
            errorDetails.containsKey("_chain3") ||
            errorDetails.containsKey("_daemon_log")
        if (hasDetails) {
            builder.setNeutralButton(firewallContext.getString(R.string.hail_fw_details)) { _, _ ->
                showErrorDetailsDialog(result)
            }
        }
        val dialog = builder.create()

        val dialogMessage = dialogView.findViewById<TextView>(R.id.hail_fw_dialogMessage)
        val selectedAppsRecyclerView = dialogView.findViewById<RecyclerView>(R.id.hail_fw_selectedAppsRecyclerView)

        dialogMessage.text = firewallContext.getString(R.string.hail_fw_operation_failed_message, failedApps.size)

        if (!errorDetails["_daemon_log"].isNullOrBlank()) {
            dialogMessage.append("\n\n${firewallContext.getString(R.string.hail_fw_ladb_daemon_log_detected_hint)}")
        }

        selectedAppsRecyclerView.layoutManager = LinearLayoutManager(firewallContext)
        selectedAppsRecyclerView.adapter = SelectedAppsAdapter(failedApps)

        sizeAppList(selectedAppsRecyclerView, failedApps.size)

        dialog.show()
    }

    private fun showErrorDetailsDialog(result: FirewallOperationReceipt) {
        val errorDetails = result.errors
        val failedApps = appList.filter { it.key in errorDetails.keys }
        if (failedApps.isEmpty()) {
            showOperationReport(result)
            return
        }

        val dialogView = LayoutInflater.from(firewallContext).inflate(R.layout.hail_fw_dialog_error_details, null)
        val dialog = FirewallDialogBuilder(firewallContext, viewLifecycleOwner)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        val messageView = dialogView.findViewById<TextView>(R.id.hail_fw_dialogErrorDetailsMessage)
        val recyclerView = dialogView.findViewById<RecyclerView>(R.id.hail_fw_errorDetailsRecyclerView)
        val btnCopy = dialogView.findViewById<android.widget.Button>(R.id.hail_fw_btnCopy)
        val btnClose = dialogView.findViewById<android.widget.Button>(R.id.hail_fw_btnClose)

        messageView.text = firewallContext.getString(R.string.hail_fw_operation_failed_message, failedApps.size)

        val list = failedApps.map { ai ->
            val err = errorDetails[ai.key]
                ?: errorDetails["_chain3"]
                ?: errorDetails["_daemon_log"]
                ?: firewallContext.getString(R.string.hail_fw_no_error_details)
            val name = if (ai.userId != 0) {
                "${ai.appName} \u00b7 ${MultiUserApps.userLabel(firewallContext, ai.userId)}"
            } else {
                ai.appName
            }
            ErrorEntry(name, ai.packageName, err, ai.userId)
        }

        recyclerView.layoutManager = LinearLayoutManager(firewallContext)
        recyclerView.adapter = ErrorDetailsAdapter(list)

        btnCopy.setText(R.string.hail_fw_copy_redacted_report)
        btnCopy.setOnClickListener { copyOperationReport(result) }

        btnClose.setOnClickListener { dialog.dismiss() }

        dialog.show()
    }

    private var profilesBottomSheet: ProfilesBottomSheet? = null

    private fun updateProfileButtonIcon() {
        val button = findViewById<com.google.android.material.button.MaterialButton>(R.id.hail_fw_profileButton) ?: return
        val active = com.aistra.hail.firewall.profiles.ProfilesStore.activeProfile(firewallContext)
        button.setIconResource(
            if (active == null) R.drawable.hail_fw_ic_profiles_24px
            else com.aistra.hail.firewall.profiles.ProfileIcons.resFor(active.icon)
        )
    }

    private fun showProfilesSheet() {
        val sheet = ProfilesBottomSheet(firewallContext, object : ProfilesBottomSheet.Listener {
            override fun onActivateProfile(profile: com.aistra.hail.firewall.model.Profile) {
                activateProfile(profile)
            }

            override fun onProfilesChanged() {
                updateProfileButtonIcon()
            }
        }, viewLifecycleOwner)
        profilesBottomSheet = sheet
        sheet.show()
    }

    private fun activateProfile(profile: com.aistra.hail.firewall.model.Profile) {
        com.aistra.hail.firewall.profiles.ProfilesStore.writeSelectionFromProfile(firewallContext, profile)
        updateProfileButtonIcon()

        firewallMode = FirewallMode.fromName(profile.firewallMode)
        showSystemApps = profile.showSystemApps

        val appModes = try { JSONObject(profile.appModesJson) } catch (e: Exception) { JSONObject() }
        for (i in appList.indices) {
            val info = appList[i]
            val selected = profile.packages.contains(info.key)
            val mode = appModes.optInt(info.key, 0)
            if (info.isSelected != selected || info.appFirewallMode != mode) {
                appList[i] = info.copy(isSelected = selected, appFirewallMode = mode)
            }
        }

        appListAdapter.setMode(firewallMode)
        updateSelectedCount()
        updateCategoryChips()

        if (!isFirewallEnabled) {
            profilesBottomSheet?.notifyActivated(profile.id)
            if (sharedPreferences.getBoolean(KEY_AUTO_ENABLE_ON_PROFILE_ACTIVATE, false) &&
                !isFirewallProcessRunning
            ) {
                profilesBottomSheet?.dismiss()
                profileEnableRequested = true
                firewallToggle.isChecked = true
            }
            sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true, smoothTransition = true)
            return
        }

        reapplyForProfileSwitch(profile)
        sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true)
    }

    private fun reapplyForProfileSwitch(profile: com.aistra.hail.firewall.model.Profile) {
        val operation = FirewallOperations.toggle(requireContext(), true)
        viewLifecycleOwner.lifecycleScope.launch {
            val result = operation.await()
            isFirewallEnabled = loadFirewallEnabled()
            activeFirewallPackages.clear()
            activeFirewallPackages.addAll(loadActivePackages())
            setToggleChecked(ManualFirewallState.intent(sharedPreferences))
            if (result.success) profilesBottomSheet?.notifyActivated(profile.id)
            showOperationResult(result)
            sortAndFilterApps(preserveScrollPosition = false, scrollToTop = true)
        }
    }

    private fun getTargetPackagesToBlock(selectedPkgs: List<String>): List<String> {
        val mode = FirewallMode.fromName(sharedPreferences.getString(KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
        return if (mode == FirewallMode.WHITELIST) {
            com.aistra.hail.firewall.utils.WhitelistFilter.compute(firewallContext, selectedPkgs, showSystemApps).toBlock
        } else {
            selectedPkgs
        }
    }

    private fun getWhitelistAllowPackages(selectedPkgs: List<String>): List<String> {
        val mode = FirewallMode.fromName(sharedPreferences.getString(KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
        return if (mode == FirewallMode.WHITELIST) {
            com.aistra.hail.firewall.utils.WhitelistFilter.compute(firewallContext, selectedPkgs, showSystemApps).toAllow
        } else {
            emptyList()
        }
    }
}
