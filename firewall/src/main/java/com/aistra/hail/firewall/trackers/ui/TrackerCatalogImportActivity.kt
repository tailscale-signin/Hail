package com.aistra.hail.firewall.trackers.ui

import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.security.AppLock
import com.aistra.hail.firewall.ui.BaseActivity
import com.aistra.hail.firewall.ui.FirewallDialogBuilder
import kotlinx.coroutines.launch

/** Nonexported SAF entry point. Only a document the user selects can reach the verifier. */
class TrackerCatalogImportActivity : BaseActivity() {
    private val model by lazy { ViewModelProvider(this)[TrackerCatalogImportViewModel::class.java] }
    private var pickerOpened = false
    private var pendingUri: Uri? = null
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
        model.restoreOutcome(savedInstanceState?.getLong("outcome_revision") ?: 0L)
        val column = trackerColumn(this)
        column.addView(trackerText(this, getString(R.string.hail_tracker_catalog_import), heading = true))
        column.addView(trackerText(this, getString(R.string.hail_tracker_catalog_trust)))
        setContentView(trackerScroll(this, column))
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                model.state.collect { result ->
                    when (result) {
                        is TrackerCatalogImportTask.State.Installed -> {
                            pendingUri = null
                            showOutcome(result.revision)
                        }
                        TrackerCatalogImportTask.State.Rejected -> {
                            pendingUri = null
                            showOutcome(-1L)
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (AppLock.isContentLocked(this)) return
        if (model.state.value != TrackerCatalogImportTask.State.Idle) return
        if (!pickerOpened) {
            pickerOpened = true
            picker.launch(arrayOf("application/json", "application/octet-stream"))
        } else importWhenUnlocked()
    }

    private fun importWhenUnlocked() {
        val uri = pendingUri ?: return
        if (AppLock.isContentLocked(this)) return
        model.start(uri)
    }

    private fun showOutcome(outcomeRevision: Long) {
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
        val outcomeRevision = when (val result = model.state.value) {
            is TrackerCatalogImportTask.State.Installed -> result.revision
            TrackerCatalogImportTask.State.Rejected -> -1L
            else -> 0L
        }
        outState.putLong("outcome_revision", outcomeRevision)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        outcomeDialog?.setOnCancelListener(null)
        outcomeDialog?.dismiss()
        outcomeDialog = null
        super.onDestroy()
    }
}
