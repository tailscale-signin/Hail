package com.aistra.hail.ui.apps

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.AppMetadataRepository
import com.aistra.hail.app.AppRisk
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerRepository
import com.aistra.hail.firewall.trackers.TrackerScanner
import com.aistra.hail.firewall.trackers.ui.TrackerFilter
import com.aistra.hail.firewall.trackers.ui.TrackerPresentation
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.utils.AppSearchIndex
import com.aistra.hail.utils.AppIconCache
import com.aistra.hail.utils.HLog
import com.aistra.hail.utils.HPackages
import kotlinx.coroutines.*

data class InstalledRow(val info: ApplicationInfo, val label: String, val frozen: Boolean, val installed: Boolean,
                        val checked: Boolean, val grayscale: Boolean, val sortTime: Long,
                        val risk: AppRisk = AppRisk(), val iconVersion: Long = 0,
                        val trackerResult: TrackerScanner.ScanResult? = null, val trackerRevision: Long = 0)

class AppsViewModel(application: Application) : AndroidViewModel(application) {
    val isRefreshing = MutableLiveData(false)
    val displayApps = MutableLiveData<List<InstalledRow>>()
    private var applications: AppMetadataRepository.Snapshot? = null
    val message = MutableLiveData<Int?>()
    var requestedQuery = ""
        private set
    private var query = ""
    private var listValid = false
    private var loading = false

    fun visibleRows(shown: List<InstalledRow>): List<InstalledRow>? =
        ListAdmission.visible(requestedQuery, query, loading || !listValid, displayApps.value, shown)

    private var loadJob: Job? = null
    private var filterJob: Job? = null
    private var queryJob: Job? = null
    private var forceRefreshRequested = false
    private var rolesRefreshRequested = false
    private val trackerListPreferences = application.getSharedPreferences("HailTrackerAppList", Application.MODE_PRIVATE)
    var trackerFilter: TrackerFilter = TrackerFilter.entries.firstOrNull {
        it.name == trackerListPreferences.getString("filter", null)
    } ?: TrackerFilter.ALL
        private set

    init {
        viewModelScope.launch {
            TrackerRepository.results.collect { updateDisplayAppList() }
        }
        viewModelScope.launch {
            TrackerPreferences.changes.collect { updateDisplayAppList() }
        }
    }

    fun setTrackerFilter(filter: TrackerFilter) {
        if (filter == trackerFilter) return
        trackerFilter = filter
        trackerListPreferences.edit().putString("filter", filter.name).apply()
        updateDisplayAppList()
    }

    fun scanApps() {
        val source = applications
        if (source == null || loading) {
            message.value = R.string.apps_wait_for_results
            return
        }
        viewModelScope.launch {
            try {
                val targets = source.sorted(HailData.SORT_NAME).filter { it.record.installed }
                    .map { it.info.packageName to HPackages.myUserId }
                if (targets.isEmpty()) {
                    message.value = R.string.apps_scan_failed
                    return@launch
                }
                TrackerRepository.requestAll(getApplication<Application>(), targets, force = true)
                message.value = R.string.app_tracker_scan_requested
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                HLog.e(error)
                message.value = R.string.apps_scan_failed
            }
        }
    }

    fun postQuery(text: String, delayTime: Long = 150L) {
        requestedQuery = text
        queryJob?.cancel()
        queryJob = viewModelScope.launch {
            delay(delayTime)
            if (query != text) {
                query = text
                updateDisplayAppList()
            }
        }
    }

    fun setChecked(pkg: String, checked: Boolean) {
        displayApps.value = displayApps.value?.map { row ->
            if (row.info.packageName == pkg) row.copy(checked = checked) else row
        }
    }

    fun updateAppList(forceRefresh: Boolean = false, refreshRoles: Boolean = false) {
        forceRefreshRequested = forceRefreshRequested || forceRefresh
        rolesRefreshRequested = rolesRefreshRequested || refreshRoles
        loadJob?.cancel()
        filterJob?.cancel()
        loading = true
        listValid = false
        isRefreshing.value = true
        loadJob = viewModelScope.launch {
            try {
                val snapshot = AppMetadataRepository.snapshot(forceRefreshRequested, rolesRefreshRequested)
                ensureActive()
                applications = snapshot
                loading = false
                forceRefreshRequested = false
                rolesRefreshRequested = false
                updateDisplayAppList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                applications = null
                loading = false
                HLog.e(error)
                isRefreshing.value = false
                message.value = R.string.apps_load_failed
            }
        }
    }

    fun updateDisplayAppList() {
        filterJob?.cancel()
        if (loading) return
        val source = applications ?: return
        listValid = false
        val search = AppSearchIndex.Query(query, HailData.fuzzySearch, HailData.nineKeySearch)
        val sort = HailData.sortBy ?: HailData.SORT_NAME
        val users = HailData.filterUserApps
        val system = HailData.filterSystemApps
        val frozenApps = HailData.filterFrozenApps
        val unfrozenApps = HailData.filterUnfrozenApps
        val riskFilter = HailData.appRiskFilter
        val gray = HailData.grayscaleIcon
        val privacyFilter = trackerFilter
        val trackerResults = TrackerRepository.results.value
        val trackerRevision = TrackerPreferences.changes.value
        filterJob = viewModelScope.launch {
            try {
                val sorted = source.sorted(if (sort == HailData.SORT_TRACKERS) HailData.SORT_NAME else sort)
                // Date sorting need not have materialized labels yet. Resolve lazy Android metadata on IO.
                val ordered = withContext(Dispatchers.IO) {
                    val filtered = sorted.mapNotNull { entry ->
                        ensureActive()
                        if (!riskFilter.matches(entry.risk.level)) return@mapNotNull null
                        if (!(if (HPackages.isSystemApp(entry.info)) system else users)) return@mapNotNull null
                        val frozen = entry.state == AppInfo.State.FROZEN
                        if (!(if (frozen) frozenApps else unfrozenApps) || !entry.search.matches(search)) return@mapNotNull null
                        val trackerResult = trackerResults[AppKey.of(HPackages.myUserId, entry.info.packageName)]
                        if (!privacyFilter.matches(trackerResult)) return@mapNotNull null
                        val timestamp = when (sort) {
                            HailData.SORT_INSTALL -> entry.firstInstallTime
                            HailData.SORT_UPDATE -> entry.lastUpdateTime
                            else -> 0L
                        }
                        InstalledRow(entry.info, entry.label, frozen, entry.record.installed,
                            false, gray, timestamp, entry.risk, maxOf(entry.iconVersion, AppIconCache.displayVersion(entry.info.packageName)),
                            trackerResult, trackerRevision)
                    }
                    if (sort == HailData.SORT_TRACKERS) filtered.sortedByDescending {
                        TrackerPresentation.trackerCount(it.trackerResult)
                    } else filtered
                }
                val checked = HailData.checkedList.mapTo(hashSetOf()) { it.packageName }
                listValid = true
                displayApps.value = ordered.map { if (it.info.packageName in checked) it.copy(checked = true) else it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                HLog.e(error)
                listValid = false
                message.value = R.string.apps_load_failed
            }
            isRefreshing.value = false
        }
    }
}
