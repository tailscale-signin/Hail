package com.aistra.hail.firewall.trackers.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aistra.hail.firewall.trackers.SignedTrackerCatalog
import com.aistra.hail.firewall.trackers.TrackerCatalogStore
import com.aistra.hail.firewall.trackers.TrackerRegistry
import com.aistra.hail.firewall.trackers.readBytesBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Retains the one import and its result across configuration changes; holds no Activity. */
internal class TrackerCatalogImportViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val task = TrackerCatalogImportTask(viewModelScope) { location ->
        withContext(Dispatchers.IO) {
            val bytes = requireNotNull(appContext.contentResolver.openInputStream(Uri.parse(location))).use {
                requireNotNull(it.readBytesBounded(SignedTrackerCatalog.MAX_ENVELOPE_BYTES)) {
                    "Selected catalog exceeds its size limit"
                }
            }
            TrackerCatalogStore.install(appContext, bytes).also {
                TrackerRegistry.catalogChanged(appContext)
            }.revision
        }
    }

    val state = task.state

    fun start(uri: Uri) = task.start(uri.toString())

    fun restoreOutcome(revision: Long) = task.restoreOutcome(revision)
}
