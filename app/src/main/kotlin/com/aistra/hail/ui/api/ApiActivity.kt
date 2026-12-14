package com.aistra.hail.ui.api

import android.content.Intent
import android.content.pm.PackageManager.NameNotFoundException
import androidx.fragment.app.FragmentActivity
import com.aistra.hail.ui.DeviceUnlock
import com.aistra.hail.ui.protectContent
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.ApiOperationReceipt
import com.aistra.hail.app.FreezeActionException
import com.aistra.hail.app.FreezeResult
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.shortcut.RebootRecoveryMatcher
import com.aistra.hail.shortcut.ShortcutPinAccessibilityService
import com.aistra.hail.ui.theme.AppTheme
import com.aistra.hail.ui.FreezeFeedback
import com.aistra.hail.utils.*
import com.aistra.hail.work.HWork.setAutoFreeze

// Only Android can dispatch to this unexported component on behalf of Hail.
class InternalActionActivity : ApiActivity()

open class ApiActivity : FragmentActivity() {
    private val unlock = DeviceUnlock(this)
    private var requestSource = "api"
    private var actionJob: Job? = null
    private var lastRequest = 0L
    private var receipt = ApiOperationReceipt()

    override fun onCreate(savedInstanceState: Bundle?) {
        window.protectContent()
        super.onCreate(savedInstanceState)
        dispatch(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dispatch(intent)
    }

    private suspend fun unlocked() = !HailData.biometricLogin || suspendCancellableCoroutine { result ->
        unlock.request { if (result.isActive) result.resume(it) }
    }

    private fun dispatch(request: Intent) = enqueue {
        receipt = ApiOperationReceipt()
        val internal = this is InternalActionActivity
        requestSource = when {
            !internal -> if (request.action == Intent.ACTION_VIEW) "hail_link" else "api"
            else -> request.getStringExtra(HailApi.EXTRA_ORIGIN) ?: "hail"
        }
        val dispatchTrace = DecisionLog.begin(requestSource, "api_dispatch")
        dispatchTrace?.event("api_operation", null, "clientOperationId" to receipt.id)
        try {
            setContent { }
            val action = HailApi.parse(request)
            setIntent(action)
            if (!unlocked()) { receipt.complete("DENIED"); return@enqueue true }
            handleAction(action.action).also { receipt.complete("SUCCESS") }
        } catch (e: Exception) {
            if (e is CancellationException) {
                receipt.interrupted()
                app.recheckSavedProtection()
            } else receipt.failed()
            if (e !is CancellationException) DecisionLog.begin(requestSource, "dispatch")?.event("dispatch_failed", null,
                "errorType" to e.javaClass.name)
            throw e
        } finally {
            dispatchTrace?.complete(receipt.status, "clientOperationId" to receipt.id,
                "changed" to receipt.changed, "failed" to receipt.failed, "workId" to receipt.workId,
                "launchOutcome" to receipt.launchOutcome)
            publishReceipt()
        }
    }

    private fun publishReceipt() {
        setResult(if (receipt.successfulOrAccepted) RESULT_OK else RESULT_CANCELED,
            Intent().putExtra(HailApi.EXTRA_OPERATION_ID, receipt.id)
                .putExtra(HailApi.EXTRA_OPERATION_STATUS, receipt.status)
                .putExtra(HailApi.EXTRA_CHANGED, receipt.changed).putExtra(HailApi.EXTRA_FAILED, receipt.failed)
                .putExtra(HailApi.EXTRA_WORK_ID, receipt.workId).putExtra(HailApi.EXTRA_LAUNCH_OUTCOME, receipt.launchOutcome))
    }

    private fun enqueue(action: suspend () -> Boolean) {
        val previous = actionJob
        val number = ++lastRequest
        actionJob = lifecycleScope.launch {
            previous?.join()
            try {
                if (action() && number == lastRequest) finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: FreezeActionException) {
                DecisionLog.change(requestSource, false)?.error("unfreeze_request_failed", null, e)
                if (number == lastRequest) finish()
            } catch (e: Exception) {
                if (number == lastRequest) setErrorContent(e)
            }
        }
    }

    private suspend fun handleAction(action: String?): Boolean {
        when (action) {
            Intent.ACTION_SHOW_APP_INFO -> {
                val pkg = requirePackage()
                if (withContext(Dispatchers.IO) { HPackages.getApplicationInfoOrNull(pkg) } == null)
                    throw NameNotFoundException(getString(R.string.app_not_installed))
                setContent { AppTheme { RedirectBottomSheet(pkg) } }
                return false
            }

            HailApi.ACTION_LAUNCH -> launchApp(requirePackage(), intent.getStringExtra(HailData.KEY_TAG))
            HailApi.ACTION_FREEZE -> changeWithFeedback(true) { setAppFrozen(requirePackage(), true) }
            HailApi.ACTION_UNFREEZE -> changeWithFeedback(false) { setAppFrozen(requirePackage(), false) }
            HailApi.ACTION_FREEZE_TAG -> changeWithFeedback(true) {
                setListFrozen(true, tagId = requireTagId, skipWhitelisted = true)
            }
            HailApi.ACTION_UNFREEZE_TAG -> changeWithFeedback(false) { setListFrozen(false, tagId = requireTagId) }

            HailApi.ACTION_FREEZE_ALL -> changeWithFeedback(true) { setListFrozen(true) }
            HailApi.ACTION_UNFREEZE_ALL -> changeWithFeedback(false) { setListFrozen(false) }
            HailApi.ACTION_FREEZE_NON_WHITELISTED -> changeWithFeedback(true) { setListFrozen(true, skipWhitelisted = true) }
            HailApi.ACTION_FREEZE_AUTO -> changeWithFeedback(true) {
                // The worker owns completion feedback; enqueueing work is not a freeze result.
                receipt.queued(setAutoFreeze(false, requestSource).toString())
                null
            }
            HailApi.ACTION_LOCK -> lockScreen(false)
            HailApi.ACTION_LOCK_FREEZE -> lockScreen(true)
            else -> throw IllegalArgumentException("Unknown action:\n$action")
        }
        return true
    }

    private fun setErrorContent(t: Throwable) = setContent { AppTheme { ErrorContent(t) } }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun RedirectBottomSheet(pkg: String) = ModalBottomSheet(
        onDismissRequest = ::finish, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column {
            Text(
                text = HPackages.getApplicationInfoOrNull(pkg)?.loadLabel(packageManager)?.toString() ?: pkg,
                modifier = Modifier.padding(
                    horizontal = dimensionResource(R.dimen.padding_medium),
                    vertical = dimensionResource(R.dimen.padding_small)
                ),
                style = MaterialTheme.typography.headlineSmall
            )
            ClickableItem(
                icon = Icons.AutoMirrored.Outlined.Launch, title = R.string.action_launch
            ) { launchApp(pkg) }
            ClickableItem(
                icon = Icons.Rounded.AcUnit, title = R.string.action_freeze
            ) {
                changeWithFeedback(true) {
                    if (!HailData.isChecked(pkg)) HailData.addCheckedApp(pkg)
                    setAppFrozen(pkg, true)
                }
            }
            ClickableItem(
                icon = Icons.Rounded.BrightnessLow, title = R.string.action_unfreeze
            ) { changeWithFeedback(false) { setAppFrozen(pkg, false) } }
        }
    }

    @Composable
    private fun ClickableItem(icon: ImageVector, @StringRes title: Int, onClick: suspend () -> Unit) = Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = {
            enqueue {
                receipt = ApiOperationReceipt()
                try {
                    if (unlocked()) { onClick(); receipt.complete("SUCCESS") } else receipt.complete("DENIED")
                    true
                } catch (cancelled: CancellationException) {
                    receipt.interrupted()
                    app.recheckSavedProtection()
                    throw cancelled
                } catch (failure: Exception) {
                    receipt.failed()
                    throw failure
                } finally { publishReceipt() }
            }
        }), verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.padding(dimensionResource(R.dimen.padding_medium))
        )
        Text(text = stringResource(title), style = MaterialTheme.typography.bodyLarge)
    }

    @Composable
    private fun ErrorContent(t: Throwable) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())
                .padding(dimensionResource(R.dimen.padding_large))) {
                Text(text = stringResource(R.string.action_needs_attention), style = MaterialTheme.typography.titleLarge)
                Text(text = t.message ?: t.javaClass.simpleName,
                    modifier = Modifier.padding(vertical = dimensionResource(R.dimen.padding_medium)))
                TextButton(onClick = ::finish) {
                    Text(text = stringResource(R.string.dismiss_action_feedback))
                }
            }
        }
    }

    private fun requirePackage(): String = requireNotNull(intent.getStringExtra(HailData.KEY_PACKAGE))

    private val requireTagId: Int
        get() = intent.getStringExtra(HailData.KEY_TAG)?.let {
            HailData.tags.find { tag -> tag.first == it }?.second
                ?: throw IllegalStateException("Tag unavailable:\n$it")
        } ?: throw IllegalArgumentException("Tag must not be null")

    private suspend fun launchApp(pkg: String, tagName: String? = null) {
        val trustedShortcut = this is InternalActionActivity && requestSource == HailApi.SHORTCUT
        if (trustedShortcut && ShortcutPinAccessibilityService.hasPendingRebootRecovery(pkg)) {
            receipt.launch("RECOVERY_PENDING")
            return
        }
        if (trustedShortcut) runCatching { ShortcutPinAccessibilityService.cancelRebootRecovery() }
            .onFailure { HLog.e(it) }
        val mode = HailData.workingMode
        val trace = DecisionLog.begin(requestSource, "launch", mode, pkg)
        try {
            val target = AppManager.prepareLaunch(pkg, mode, trace, onUnfreezeResult = { result ->
                receipt.changed(result.changed.size, result.failed.size + result.missing.size + result.firewallFailures.size)
            }) {
                if (tagName != null) {
                    val tagId = HailData.tags.find { it.first == tagName }?.second
                        ?: throw IllegalStateException("Tag unavailable:\n$tagName")
                    changeWithFeedback(false) { setListFrozen(false, tagId = tagId, trace = trace) }
                }
            } ?: run {
                receipt.launch("NOT_DISPATCHED")
                trace?.complete(receipt.status, "launchOutcome" to "NOT_DISPATCHED", "changed" to receipt.changed,
                    "failed" to receipt.failed)
                return
            }
            // The system may intercept a suspended app and the user may cancel its recovery dialog.
            val recoveryPending = withContext(Dispatchers.IO) { HPackages.isAppSuspended(pkg) }
            if (trustedShortcut && recoveryPending && HailData.rebootSafeFreezing) {
                // Immediately after a reboot Android may still be binding the user-enabled service.
                // Never enable it programmatically, and never wait indefinitely.
                if (!ShortcutPinAccessibilityService.isConnected() &&
                    ShortcutPinAccessibilityService.isAuthorizedInSettings(this)) {
                    withTimeoutOrNull(3_000L) {
                        while (!ShortcutPinAccessibilityService.isConnected() &&
                            ShortcutPinAccessibilityService.isAuthorizedInSettings(this@ApiActivity)) delay(50)
                    }
                }
                if (ShortcutPinAccessibilityService.isConnected() &&
                    ShortcutPinAccessibilityService.isEnabled(this) &&
                    ShortcutPinAccessibilityService.isAuthorizedInSettings(this)) {
                    val spec = withContext(Dispatchers.IO) { RebootRecoveryMatcher.prepare(pkg, mode) }
                    if (spec != null) runCatching { ShortcutPinAccessibilityService.beginRebootRecovery(spec) }
                        .onFailure { HLog.e(it) }
                }
            }
            val launchFence = LaunchDiagnostics.beforeDispatch()
            try {
                startActivity(target)
                receipt.launch(if (recoveryPending) "RECOVERY_DISPATCHED" else "DISPATCHED")
            } catch (e: RuntimeException) {
                if (trustedShortcut) runCatching { ShortcutPinAccessibilityService.cancelRebootRecovery() }
                    .onFailure { HLog.e(it) }
                trace?.error("launch_failed", pkg, e)
                receipt.launch("DISPATCH_FAILED")
                trace?.complete(if (receipt.changed > 0 || receipt.failed > 0) "PARTIAL" else "DISPATCH_FAILED",
                    "launchOutcome" to "DISPATCH_FAILED", "errorType" to e.javaClass.simpleName,
                    "changed" to receipt.changed, "prerequisiteFailures" to receipt.failed)
                throw e
            }
            if (!recoveryPending) app.recordLaunch(pkg)
            else app.observeNativeRebootRecovery(pkg)
            LaunchDiagnostics.dispatched(pkg, trace, launchFence, recoveryPending, receipt.failed)
        } catch (cancelled: CancellationException) {
            trace?.complete("CANCELLED_UNKNOWN", "launchOutcome" to receipt.launchOutcome,
                "changed" to receipt.changed, "reconciliationRequired" to true, "rollbackVerified" to false)
            throw cancelled
        } catch (failure: Exception) {
            if (receipt.launchOutcome == null) receipt.launch("NOT_DISPATCHED")
            if (receipt.launchOutcome != "DISPATCH_FAILED") trace?.error(
                if (receipt.launchOutcome in setOf("DISPATCHED", "RECOVERY_DISPATCHED")) "launch_post_dispatch_failed"
                else "launch_preparation_failed", pkg, failure)
            trace?.complete(if (receipt.changed > 0 || receipt.launchOutcome in setOf("DISPATCHED", "RECOVERY_DISPATCHED")) "PARTIAL" else "FAILED",
                "launchOutcome" to receipt.launchOutcome, "changed" to receipt.changed,
                "failed" to receipt.failed, "errorType" to failure.javaClass.simpleName)
            throw failure
        }
    }

    private suspend fun setAppFrozen(pkg: String, frozen: Boolean): FreezeResult {
        val trace = DecisionLog.change(requestSource, frozen, pkg = pkg)
        if (pkg == packageName) {
            trace?.skipped(pkg, "API cannot change Hail itself")
            trace?.complete("DENIED", "reason" to "SELF_TARGET")
            throw SecurityException(getString(R.string.permission_denied))
        }
        if (frozen && !HailData.isChecked(pkg)) {
            trace?.skipped(pkg, "API freeze requires a package in the Hail list")
            trace?.complete("DENIED", "reason" to "UNMANAGED_TARGET")
            throw SecurityException("Package not checked")
        }
        return AppManager.changeFrozen(listOf(pkg), frozen, includeLabel = false, source = requestSource, trace = trace)
    }

    private suspend fun setListFrozen(
        frozen: Boolean, tagId: Int? = null, skipWhitelisted: Boolean = false,
        trace: DecisionTrace? = DecisionLog.change(requestSource, frozen)
    ): FreezeResult {
        val packages = HailData.checkedList.mapNotNull {
            val reason = when {
                tagId != null && tagId !in it.tagIdList -> "Outside the requested tag"
                skipWhitelisted && it.whitelisted -> "Whitelisted for this action"
                else -> null
            }
            if (reason == null) it.packageName else {
                trace?.skipped(it.packageName, reason)
                null
            }
        }
        return AppManager.changeFrozen(packages, frozen, includeLabel = false, source = requestSource, trace = trace)
    }

    /** Explicit freeze feedback reports the completed result; thaw and launch remain quiet. */
    private suspend fun changeWithFeedback(frozen: Boolean, action: suspend () -> FreezeResult?) {
        try {
            val result = action()
            if (result != null) receipt.changed(result.changed.size,
                result.failed.size + result.missing.size + result.firewallFailures.size)
            if (frozen && result != null) FreezeFeedback.show(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            receipt.failed()
            DecisionLog.change(requestSource, frozen)?.error("package_change_request_failed", null, e)
            if (frozen) FreezeFeedback.showFailure()
        }
    }

    private suspend fun lockScreen(freezeAll: Boolean) {
        if (freezeAll) changeWithFeedback(true) { setListFrozen(true) }
        if (!withContext(Dispatchers.IO) { AppManager.lockScreen }) throw IllegalStateException(getString(R.string.permission_denied))
    }
}
