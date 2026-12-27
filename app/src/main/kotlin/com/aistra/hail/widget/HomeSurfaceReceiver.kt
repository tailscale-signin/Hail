package com.aistra.hail.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.HailData
import com.aistra.hail.utils.HLog
import com.aistra.hail.utils.HShortcuts
import com.aistra.hail.utils.AppIconCache
import com.aistra.hail.app.AppMetadataRepository
import com.aistra.hail.firewall.utils.MultiUserApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Rebind existing surfaces after boot, an app upgrade, or a current-profile package change. */
class HomeSurfaceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val restart = intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        // Screen broadcasts use a runtime receiver. Restore it without waiting for the next UI launch.
        if (restart && (HailData.autoFreezeAfterLock || HailData.skipNotifyingApp)) app.setAutoFreezeService()
        val pkg = intent.data?.schemeSpecificPart
        val metadataChanged = intent.action in setOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REMOVED,
            Intent.ACTION_PACKAGE_REPLACED)
        if (pkg != null) {
            com.aistra.hail.app.AppManager.invalidateUndo(setOf(pkg), identityChanged = metadataChanged)
            AppMetadataRepository.invalidate(listOf(pkg), metadataChanged, coalesce = true)
            if (metadataChanged) AppIconCache.invalidatePackage(pkg)
            MultiUserApps.invalidate()
        }
        val changed = if (pkg != null && intent.action in setOf(Intent.ACTION_PACKAGE_ADDED,
                Intent.ACTION_PACKAGE_REPLACED)) setOf(pkg) else emptySet()
        HomeSurfaceRefresh.schedule(context.applicationContext,
            repairPins = restart,
            changedPackages = changed,
            completion = goAsync())
    }
}

/** A bulk freeze may send hundreds of package broadcasts. Merge them and preserve a trailing refresh. */
internal object HomeSurfaceRefresh {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var job: Job? = null
    private var dirty = false
    private var repair = false
    private val changedPackages = mutableSetOf<String>()
    private val completions = mutableListOf<BroadcastReceiver.PendingResult>()

    fun schedule(context: Context, repairPins: Boolean = false, changedPackages: Set<String> = emptySet(),
                 completion: BroadcastReceiver.PendingResult? = null) = synchronized(lock) {
        dirty = true
        repair = repair || repairPins
        this.changedPackages.addAll(changedPackages)
        completion?.let(completions::add)
        if (job != null) return@synchronized
        job = scope.launch {
            while (true) {
                delay(250)
                val (repairNow, packagesNow, callbacks) = synchronized(lock) {
                    val snapshot = Triple(repair, this@HomeSurfaceRefresh.changedPackages.toSet(), completions.toList())
                    dirty = false
                    repair = false
                    completions.clear()
                    this@HomeSurfaceRefresh.changedPackages.clear()
                    snapshot
                }
                try {
                    // Do not scan every pinned shortcut for each app in a bulk freeze operation.
                    if (repairNow || packagesNow.isNotEmpty())
                        HShortcuts.refreshPinnedAppShortcutsIfNeeded(packagesNow, repairNow)
                } catch (e: RuntimeException) {
                    HLog.e(e)
                }
                try {
                    // A widget failure must not discard pending shortcut metadata changes.
                    AllAppsWidget.refresh(context)
                } catch (e: RuntimeException) {
                    HLog.e(e)
                } finally {
                    callbacks.forEach { it.finish() }
                }
                val done = synchronized(lock) {
                    if (dirty) false else { job = null; true }
                }
                if (done) break
            }
        }
    }
}
