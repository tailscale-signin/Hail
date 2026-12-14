package com.aistra.hail.firewall.trackers.ui

import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.security.AppLock
import com.aistra.hail.firewall.trackers.SignedTrackerCatalog
import com.aistra.hail.firewall.trackers.TrackerCatalogStore
import com.aistra.hail.firewall.trackers.TrackerRegistry
import com.aistra.hail.firewall.trackers.readBytesBounded
import com.aistra.hail.firewall.ui.BaseActivity
import com.aistra.hail.firewall.ui.FirewallDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Nonexported SAF entry point. Only a document the user selects can reach the verifier. */
class TrackerCatalogImportActivity : BaseActivity() {
    private var pickerOpened = false
    private var pendingUri: Uri? = null
    private var importing = false
    private var outcomeRevision = 0L // positive = installed; -1 = rejected; 0 = no result yet
    private var outcomeDialog: androidx.appcompat.app.AlertDialog? = null
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) finish() else {
            pendingUri = uri
            importWhenUnlocked()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pickerOpened = savedInstanceState?.getBoolean("picker_opened") ?: false
        pendingUri = savedInstanceState?.getString("pending_uri")?.let(Uri::parse)
        outcomeRevision = savedInstanceState?.getLong("outcome_revision") ?: 0L
        val column = trackerColumn(this)
        column.addView(trackerText(this, getString(R.string.hail_tracker_catalog_import), heading = true))
        column.addView(trackerText(this, getString(R.string.hail_tracker_catalog_trust)))
        setContentView(trackerScroll(this, column))
    }

    override fun onResume() {
        super.onResume()
        if (AppLock.isContentLocked(this)) return
        if (outcomeRevision != 0L) showOutcome()
        else if (!pickerOpened) {
            pickerOpened = true
            picker.launch(arrayOf("application/json", "application/octet-stream"))
        } else importWhenUnlocked()
    }

    private fun importWhenUnlocked() {
        val uri = pendingUri ?: return
        if (importing || AppLock.isContentLocked(this)) return
        importing = true
        lifecycleScope.launch {
            try {
                val catalog = withContext(Dispatchers.IO) {
                    val bytes = contentResolver.openInputStream(uri)?.use {
                        it.readBytesBounded(SignedTrackerCatalog.MAX_ENVELOPE_BYTES)
                    }
                    requireNotNull(bytes) { getString(R.string.hail_tracker_catalog_size_error) }
                    TrackerCatalogStore.install(applicationContext, bytes).also {
                        TrackerRegistry.catalogChanged(applicationContext)
                    }
                }
                pendingUri = null
                outcomeRevision = catalog.revision
                showOutcome()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                pendingUri = null
                outcomeRevision = -1L
                showOutcome()
            }
        }
    }

    private fun showOutcome() {
        if (isFinishing || AppLock.isContentLocked(this) || outcomeDialog?.isShowing == true) return
        outcomeDialog = FirewallDialogBuilder(this)
            .setTitle(if (outcomeRevision > 0) R.string.hail_tracker_catalog_import else R.string.hail_tracker_catalog_rejected)
            .setMessage(if (outcomeRevision > 0) getString(R.string.hail_tracker_catalog_installed, outcomeRevision)
                else getString(R.string.hail_tracker_catalog_rejected_help))
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("picker_opened", pickerOpened)
        outState.putString("pending_uri", pendingUri?.toString())
        outState.putLong("outcome_revision", outcomeRevision)
        super.onSaveInstanceState(outState)
    }
}
