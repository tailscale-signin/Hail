package com.aistra.hail.ui.apps

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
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
    private var query = ""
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
        viewModelScope.launch {
            val source = applications ?: return@launch
            val targets = source.sorted(HailData.SORT_NAME).filter { it.record.installed }
                .map { it.info.packageName to HPackages.myUserId }
            TrackerRepository.requestAll(getApplication<Application>(), targets, force = true)
        }
    }

    fun postQuery(text: String, delayTime: Long = 150L) {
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
        isRefreshing.value = true
        loadJob = viewModelScope.launch {
            try {
                applications = AppMetadataRepository.snapshot(forceRefreshRequested, rolesRefreshRequested)
                forceRefreshRequested = false
                rolesRefreshRequested = false
                updateDisplayAppList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                HLog.e(error)
                isRefreshing.value = false
            }
        }
    }

    fun updateDisplayAppList() {
        filterJob?.cancel()
        val source = applications ?: return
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
            val sorted = source.sorted(if (sort == HailData.SORT_TRACKERS) HailData.SORT_NAME else sort)
            // Date sorting need not have materialized labels yet. Resolve lazy Android metadata on IO.
            val filtered = withContext(Dispatchers.IO) {
                sorted.mapNotNull { entry ->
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
            }
            val checked = HailData.checkedList.mapTo(hashSetOf()) { it.packageName }
            val ordered = if (sort == HailData.SORT_TRACKERS) filtered.sortedByDescending {
                TrackerPresentation.trackerCount(it.trackerResult)
            } else filtered
            displayApps.value = ordered.map { if (it.info.packageName in checked) it.copy(checked = true) else it }
            isRefreshing.value = false
        }
    }
}
