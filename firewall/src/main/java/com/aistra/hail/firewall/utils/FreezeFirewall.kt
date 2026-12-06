package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.receivers.ScreenLockModeReceiver
import com.aistra.hail.firewall.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Automatic freeze ownership is independent of manual selection/profile/global mode.
 * The kernel journal still owns the actual UID mutation and verifies readback.
 * Never infer freeze ownership from the active/selected set alone.
 */
object FreezeFirewall {
    private const val KEY_OWNERS = "freeze_firewall_owners"
    private const val KEY_PENDING = "freeze_firewall_pending"
    private const val KEY_RELEASES = "freeze_firewall_pending_releases_v2"
    private const val KEY_BOOT = "freeze_firewall_verified_boot"
    private const val KEY_VERIFIED = "freeze_firewall_verified_keys"
    private const val TAG = "FreezeFirewall"

    private fun prefs(context: Context) = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
    fun owners(context: Context): Set<String> = owners(prefs(context))
    fun owners(prefs: SharedPreferences): Set<String> = prefs.getStringSet(KEY_OWNERS, emptySet()).orEmpty().toSet()
    private fun pending(prefs: SharedPreferences): Set<String> = prefs.getStringSet(KEY_PENDING, emptySet()).orEmpty().toSet()
    private fun releases(prefs: SharedPreferences): Set<String> = prefs.getStringSet(KEY_RELEASES, emptySet()).orEmpty().toSet()
    fun tracked(context: Context): Set<String> = prefs(context).let { owners(it) + pending(it) + releases(it) }

    /** Every independent owner that manual operations must preserve. */
    fun protectionOwners(context: Context): Set<String> = tracked(context) + PrivacyEnforcementCoordinator.trackedLockdownKeys(context)
    internal fun verifiedProtection(context: Context, prefs: SharedPreferences): Set<String> =
        verifiedKeys(context, prefs) + PrivacyEnforcementCoordinator.verifiedLockdownKeys(context)

    /** Include unverified ownership and pending intent when a package event narrows a retry. */
    fun retryKeys(context: Context): Set<String> {
        val prefs = prefs(context)
        return FreezeFirewallPolicy.retryKeys(owners(prefs), pending(prefs), verifiedKeys(context, prefs)) + releases(prefs)
    }

    private fun boot(context: Context): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun bootVerified(context: Context, prefs: SharedPreferences): Boolean =
        boot(context).let { it >= 0 && prefs.getInt(KEY_BOOT, -2) == it }

    /** Only readback-confirmed automatic rules from this boot are considered active. */
    internal fun verifiedKeys(context: Context, prefs: SharedPreferences): Set<String> =
        if (bootVerified(context, prefs)) prefs.getStringSet(KEY_VERIFIED, emptySet()).orEmpty().toSet() - releases(prefs)
        else emptySet()

    /** Called under stateLock before automatic state changes, including verification invalidation. */
    internal fun prepareBoot(prefs: SharedPreferences, currentBoot: Int): Boolean {
        if (currentBoot < 0) return false
        val previousBoot = prefs.getInt(KEY_BOOT, -1)
        if (previousBoot == currentBoot) return true
        val release = releases(prefs)
        val debt = FreezeFirewallPolicy.rebootAcquisitions(previousBoot, currentBoot, owners(prefs), release)
        val previousAutomatic = prefs.getStringSet(KEY_VERIFIED, emptySet()).orEmpty().toSet()
        val currentManual = if (prefs.getInt(ManualFirewallState.KEY_BOOT, -1) == currentBoot)
            ManualFirewallState.verifiedKeys(prefs) else emptySet()
        // The boot marker must never advance without the corresponding durable recovery debt.
        // A process death leaves either the old boot or this complete transaction to resume.
        return prefs.edit()
            .putStringSet(KEY_PENDING, (pending(prefs) + debt) - release)
            .putInt(KEY_BOOT, currentBoot)
            .putStringSet(KEY_VERIFIED, emptySet())
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES,
                FirewallUtils.loadActivePackages(prefs) - (previousAutomatic - currentManual))
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
            .commit()
    }

    /** Used by Home; pending intent alone is never a red shield. */
    fun activeKeys(context: Context): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptySet()
        val prefs = prefs(context)
        val verified = verifiedKeys(context, prefs)
        if (!FirewallUtils.loadFirewallEnabled(prefs)) return verified + PrivacyEnforcementCoordinator.verifiedLockdownKeys(context)
        val currentBoot = boot(context)
        val manual = if (currentBoot >= 0 && prefs.getInt(ManualFirewallState.KEY_BOOT, -2) == currentBoot)
            ManualFirewallState.verifiedKeys(prefs) else emptySet()
        // The active list excludes temporary foreground leases; selections and pending intent
        // do not constitute verified enforcement, including after an app upgrade or reboot.
        return verified + manual.intersect(FirewallUtils.loadActivePackages(prefs)) + PrivacyEnforcementCoordinator.verifiedLockdownKeys(context)
    }

    private fun saveVerifiedState(context: Context, prefs: SharedPreferences, verified: Set<String>, active: Set<String>,
                                  newOwners: Set<String>? = null, newPending: Set<String>? = null): Boolean {
        val currentBoot = boot(context)
        if (currentBoot < 0) return false
        val previousBoot = prefs.getInt(KEY_BOOT, -1)
        val debt = FreezeFirewallPolicy.rebootAcquisitions(previousBoot, currentBoot, newOwners ?: owners(prefs), releases(prefs))
        val currentManual = if (prefs.getInt(ManualFirewallState.KEY_BOOT, -1) == currentBoot)
            ManualFirewallState.verifiedKeys(prefs) else emptySet()
        val staleAutomatic = if (previousBoot != currentBoot)
            prefs.getStringSet(KEY_VERIFIED, emptySet()).orEmpty().toSet() - verified - currentManual
        else emptySet()
        if (!prepareBoot(prefs, currentBoot)) return false
        return prefs.edit()
            .apply { newOwners?.let { putStringSet(KEY_OWNERS, it.toSet()) } }
            .putStringSet(KEY_PENDING, ((newPending ?: pending(prefs)) + debt) - releases(prefs))
            .putInt(KEY_BOOT, currentBoot)
            .putStringSet(KEY_VERIFIED, verified.toSet())
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, active - staleAutomatic)
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
            .commit()
    }

    private suspend fun group(context: Context, key: String): Set<String> =
        (PerUidFirewall.foregroundGroup(context, key) + key).toSet()

    suspend fun protectedKeys(context: Context, prefs: SharedPreferences): Set<String> =
        (owners(prefs) + PrivacyEnforcementCoordinator.trackedLockdownKeys(context)).flatMap { group(context, it) }.toSet()

    private fun unsupported(context: Context): String? = when {
        Build.VERSION.SDK_INT < 33 -> "Automatic UID firewall requires Android 13 or newer"
        !FirewallUtils.checkBackendReady(context, showToast = false) -> "Firewall backend is not ready [BACKEND_NOT_READY]"
        else -> null
    }

    /** A conditional manual rule is enabled even when it temporarily allows network access. */
    fun enabledKeys(context: Context): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptySet()
        val prefs = prefs(context)
        return activeKeys(context) + manualTargets(context, prefs, effective = false)
    }

    private fun manualTargets(context: Context, prefs: SharedPreferences, effective: Boolean = true): Set<String> {
        if (!FirewallUtils.loadFirewallEnabled(prefs)) return emptySet()
        val selected = FirewallUtils.loadSelectedApps(context, prefs)
        val mode = FirewallUtils.firewallMode(prefs)
        val candidates = if (mode == FirewallMode.WHITELIST)
            WhitelistFilter.compute(context, selected, prefs.getBoolean(MainActivity.KEY_SHOW_SYSTEM_APPS, false)).toBlock
        else selected
        if (!effective || mode == FirewallMode.FOCUS_TRACKER) return candidates.toSet()
        return FirewallTargets.effectiveBlockList(mode, candidates, ScreenLockModeReceiver.isDeviceLocked(context),
            FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))).toSet()
    }

    private fun saveOwners(prefs: SharedPreferences, keys: Set<String>): Boolean =
        prefs.edit().putStringSet(KEY_OWNERS, keys.toSet()).commit()

    /** Apply only after Hail confirms the package transition; ownership survives process death. */
    suspend fun onTransition(context: Context, packages: Set<String>, frozen: Boolean): Map<String, String> =
        withContext(Dispatchers.IO) {
            if (packages.isEmpty()) return@withContext emptyMap()
            // A durable explicit release wins over a delayed freeze event, including after
            // process death between verified kernel restoration and preference cleanup.
            val releaseTargets = packages.intersect(releases(prefs(context)))
            val releaseErrors = linkedMapOf<String, String>()
            for (key in releaseTargets) disableExplicitly(context, key)?.let { releaseErrors[key] = it }
            val remainingPackages = packages - releaseTargets
            if (remainingPackages.isEmpty()) return@withContext releaseErrors
            val changes = FirewallUtils.stateLock.withLock {
                val prefs = prefs(context)
                if (!prepareBoot(prefs, boot(context))) return@withLock remainingPackages.associateWith {
                    "Could not persist automatic reboot recovery [POLICY_STORE_FAILED]"
                }
                val oldOwners = owners(prefs)
                val oldPending = pending(prefs)
                // A concurrent Home action may record a release after the snapshot above.
                // Recheck inside the common mutation lock before acquiring any deny.
                val currentPackages = remainingPackages - releases(prefs)
                val candidates = if (frozen) currentPackages else currentPackages.intersect(oldOwners + oldPending)
                if (candidates.isEmpty()) return@withLock emptyMap()
                // Thawing cancels acquisition debt even when the backend is unavailable.
                // Any owner already persisted for that request still needs verified cleanup.
                if (!frozen && oldPending.any { it in candidates } &&
                    !prefs.edit().putStringSet(KEY_PENDING, oldPending - candidates).commit())
                    return@withLock candidates.associateWith { "Could not cancel pending firewall rules" }
                val work = if (frozen) candidates else candidates.intersect(oldOwners)
                if (work.isEmpty()) return@withLock emptyMap()
                // Share UID alias resolution only inside this verified ownership transaction.
                val aliasesByPackage = mutableMapOf<String, Set<String>>()
                try {
                    if (frozen) {
                        val existing = activeKeys(context)
                        val needsRule = work.filterTo(linkedSetOf()) { pkg ->
                            val aliases = aliasesByPackage.getOrPut(pkg) { group(context, pkg) }
                            FreezeFirewallPolicy.needsOwner(aliases, oldOwners, existing)
                        }
                        val changingAliases = needsRule.flatMap { aliasesByPackage.getValue(it) }.toSet()
                        if (!prefs.edit().putStringSet(KEY_PENDING, (oldPending - work) + needsRule)
                                .putStringSet(KEY_VERIFIED, verifiedKeys(context, prefs) - changingAliases)
                                .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, FirewallUtils.loadActivePackages(prefs) - changingAliases)
                                .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis()).commit())
                            return@withLock needsRule.associateWith { "Could not persist pending firewall rules" }
                        if (needsRule.isEmpty()) return@withLock emptyMap()
                        unsupported(context)?.let { detail ->
                            ManualFirewallState.invalidateVerification(prefs, changingAliases)
                            return@withLock needsRule.associateWith { detail }
                        }
                        changeLocked(context, prefs, needsRule, true, aliasesByPackage)
                    } else {
                        unsupported(context)?.let { detail -> return@withLock work.associateWith { detail } }
                        changeLocked(context, prefs, work, false, aliasesByPackage)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Firewall transition could not be verified", e)
                    work.associateWith { e.message ?: e.javaClass.simpleName }
                }
            }
            releaseErrors + changes
        }

    private suspend fun changeLocked(context: Context, prefs: SharedPreferences, packages: Set<String>, frozen: Boolean,
                                     aliasesByPackage: MutableMap<String, Set<String>>): Map<String, String> {
        val errors = linkedMapOf<String, String>()
        val oldOwners = owners(prefs)
        var active = activeKeys(context)
        var verified = verifiedKeys(context, prefs)
        val manualEnabled = FirewallUtils.loadFirewallEnabled(prefs)
        val groups = packages.associateWith { pkg -> aliasesByPackage.getOrPut(pkg) { group(context, pkg) } }
        val manual = manualTargets(context, prefs) + PrivacyEnforcementCoordinator.trackedLockdownKeys(context)
        val eligible = packages.filterTo(linkedSetOf()) { pkg ->
            val aliases = groups.getValue(pkg)
            val uid = if (frozen) PerUidFirewall.resolveUidChecked(context, pkg) else null
            val error = FreezeFirewallPolicy.eligibilityError(frozen, uid,
                protectedAlias = aliases.any { it == context.packageName || ShizukuPackageResolver.isShizukuPackage(context, AppKey.packageOf(it)) },
                blockable = PerUidFirewall.isBlockableKey(context, pkg))
            if (error != null) errors[pkg] = error
            error == null
        }
        if (frozen) {
            val acquire = eligible.filterTo(linkedSetOf()) { pkg ->
                val aliases = groups.getValue(pkg)
                // A pre-existing Hail rule must remain independently owned by the Firewall tab.
                // If another freeze owns this UID, take a separate reference for this package.
                FreezeFirewallPolicy.needsOwner(aliases, oldOwners, active)
            }
            if (acquire.isEmpty()) {
                prefs.edit().putStringSet(KEY_PENDING, pending(prefs) - (packages - errors.keys)).apply()
                return errors
            }
            // Keep acquisition debt until a fresh deny and its saved evidence both succeed.
            // Losing the backend after ownership is saved must not erase an authorized retry.
            if (!prefs.edit().putStringSet(KEY_OWNERS, oldOwners + acquire)
                    .putStringSet(KEY_PENDING, pending(prefs) + acquire).commit()) {
                return errors + acquire.associateWith { "Could not persist automatic firewall ownership" }
            }
            if (!PerUidFirewall.setChainEnabled(context, true)) {
                ManualFirewallState.invalidateVerification(prefs, acquire.flatMap { groups.getValue(it) }.toSet())
                return errors + acquire.associateWith { PerUidFirewall.lastError.ifBlank { "Firewall chain could not be enabled" } }
            }
            val rules = acquire.toList()
            val outcomes = PerUidFirewall.setRules(context, rules.map { it to PerUidFirewall.RULE_DENY })
            rules.forEachIndexed { i, pkg ->
                val outcome = outcomes[i]
                if (outcome.success) {
                    active = active + groups.getValue(pkg)
                    verified = verified + groups.getValue(pkg)
                } else errors[pkg] = outcome.error
            }
            ManualFirewallState.invalidateVerification(prefs, errors.keys.flatMap { groups[it].orEmpty() }.toSet())
            if (!saveVerifiedState(context, prefs, verified, active,
                    newPending = pending(prefs) - (acquire - errors.keys))) {
                acquire.forEach { errors.putIfAbsent(it, "Could not persist verified firewall state") }
            }
            return errors
        }

        val remaining = (oldOwners - eligible).toMutableSet()
        val release = eligible.filterTo(linkedSetOf()) { pkg ->
            val aliases = groups.getValue(pkg)
            // Other frozen siblings and active manual policies both retain the UID deny.
            FreezeFirewallPolicy.mayRelease(aliases, remaining, manual)
        }.toList()
        val releasingAliases = release.flatMap { groups.getValue(it) }.toSet()
        verified = verified - releasingAliases
        active = active - releasingAliases
        if (!saveVerifiedState(context, prefs, verified, active))
            return errors + eligible.associateWith { "Could not persist pending firewall cleanup [POLICY_STORE_FAILED]" }
        val results = PerUidFirewall.setRules(context, release.map { it to PerUidFirewall.RULE_DEFAULT })
        release.forEachIndexed { i, pkg ->
            val outcome = results[i]
            if (outcome.success) active = active - groups.getValue(pkg)
            else {
                remaining.add(pkg)
                errors[pkg] = outcome.error
            }
        }
        // Transferring a deny to a manual policy does not leave a phantom automatic rule.
        val retainedAliases = remaining.flatMap { pkg -> aliasesByPackage.getOrPut(pkg) { group(context, pkg) } }.toSet()
        verified = verified.intersect(retainedAliases)
        // Owner removal and verified evidence must commit together. An interrupted cleanup
        // otherwise leaves a verified badge with no owner remaining to request recovery.
        if (!saveVerifiedState(context, prefs, verified, active, remaining)) {
            return errors + eligible.associateWith { "Could not persist verified firewall cleanup" }
        }
        if (!manualEnabled && remaining.isEmpty() && active.isEmpty() &&
            PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isEmpty() && !PerUidFirewall.setChainEnabled(context, false)) {
            // Keep the last request retryable until journal/chain restoration is confirmed.
            saveOwners(prefs, oldOwners.intersect(eligible))
            eligible.forEach { errors[it] = PerUidFirewall.lastError.ifBlank { "Firewall chain cleanup could not be verified" } }
        }
        return errors
    }

    /**
     * Recheck effective network rules for every owned candidate, even if its cached badge was verified.
     * Package readback, network readback and new acquisition are separate decisions. An unknown
     * package state never acquires protection, while an explicit pending release remains authorized.
     */
    suspend fun reconcile(context: Context, frozen: Set<String>, thawed: Set<String>,
                          unknown: Set<String> = emptySet()): FreezeFirewallReconcileResult = withContext(Dispatchers.IO) {
        val previousActive = activeKeys(context)
        val requested = frozen + thawed + unknown
        val original = tracked(context).intersect(requested)
        val errors = linkedMapOf<String, String>()
        val checked = linkedSetOf<String>()
        val fresh = linkedSetOf<String>()
        val considered = original.toMutableSet()
        val releaseRequests = releases(prefs(context)).intersect(requested)
        for (key in releaseRequests) {
            checked.add(key)
            disableExplicitly(context, key)?.let { errors[key] = it }
        }
        val stateTargets = FreezeFirewallPolicy.reconcileTargets(tracked(context), frozen, thawed, unknown,
            releases(prefs(context)) + releaseRequests)
        if (stateTargets.thawed.isNotEmpty()) {
            checked.addAll(stateTargets.thawed)
            errors.putAll(onTransition(context, stateTargets.thawed, false))
        }
        val acquire = FirewallUtils.stateLock.withLock {
            val prefs = prefs(context)
            if (!prepareBoot(prefs, boot(context))) {
                original.forEach { errors[it] = "Could not persist automatic reboot recovery [POLICY_STORE_FAILED]" }
                return@withLock emptySet<String>()
            }
            val targets = FreezeFirewallPolicy.reconcileTargets(tracked(context), stateTargets.frozen, emptySet(),
                stateTargets.unknown, releases(prefs))
            val aliases = mutableMapOf<String, Set<String>>()
            suspend fun aliasesFor(keys: Set<String>): Set<String> = keys.flatMap { key ->
                aliases.getOrPut(key) { group(context, key) }
            }.toSet()
            val touched = targets.frozen + targets.unknown
            val touchedAliases = aliasesFor(touched)
            if (!invalidateEvidence(context, prefs, touchedAliases)) {
                touched.forEach { errors[it] = "Could not persist pending network verification [POLICY_STORE_FAILED]" }
                return@withLock emptySet<String>()
            }
            targets.unknown.forEach { errors[it] = "Package state could not be confirmed [PACKAGE_STATE_UNAVAILABLE]" }
            val owned = targets.frozen.intersect(owners(prefs))
            checked.addAll(owned)
            val unavailable = unsupported(context)
            var observations = if (unavailable == null) verifyOwned(context, owned) else
                owned.associateWith { PerUidFirewall.RuleOutcome(false, unavailable) }
            val chainErrors = observations.values.map { it.error }.filter { "[UID_CHAIN_READBACK]" in it }
            if (chainErrors.isNotEmpty()) {
                // A disabled/unreadable shared chain invalidates all automatic evidence, including
                // apps outside a scoped package event. Repair the chain once, then read the owned
                // rules again; unchanged UIDs are never replayed just to recover the chain.
                val allOwners = owners(prefs) - releases(prefs)
                val allAliases = aliasesFor(allOwners)
                considered.addAll(allOwners)
                if (!invalidateEvidence(context, prefs, allAliases)) {
                    allOwners.forEach { errors[it] = "Could not invalidate shared chain evidence [POLICY_STORE_FAILED]" }
                    return@withLock emptySet<String>()
                }
                val permanentFailure = chainErrors.firstOrNull { !FirewallRetryPolicy.mayRetry(listOf(it)) }
                if (permanentFailure != null) {
                    // A permission/capability failure must not become a chain mutation or lose
                    // its permanent category when invalidation expands to other owners.
                    observations = (allOwners - targets.unknown - stateTargets.thawed).associateWith {
                        PerUidFirewall.RuleOutcome(false, permanentFailure)
                    }
                } else if (!FreezeFirewallPolicy.mayRestoreChain(allOwners, targets.frozen, chainErrors)) {
                    // A scoped event cannot reactivate rules for owners whose current package
                    // state was not checked. The bounded trailing pass receives these keys.
                    observations = (allOwners - targets.unknown - stateTargets.thawed).associateWith {
                        PerUidFirewall.RuleOutcome(false, "Confirm all owned package states before shared chain recovery [UID_CHAIN_READBACK]")
                    }
                } else {
                    val repair = PerUidFirewall.setChainEnabledOutcome(context, true)
                    observations = if (repair.success) {
                        checked.addAll(allOwners)
                        verifyOwned(context, allOwners)
                    } else allOwners.associateWith {
                        val detail = repair.error.ifBlank { "Chain recovery remains unverified" }
                        PerUidFirewall.RuleOutcome(false, "$detail [UID_CHAIN_READBACK]")
                    }
                }
            }
            observations.forEach { (key, result) ->
                if (result.success) fresh.add(key) else errors[key] = result.error
            }
            val confirmedAliases = aliasesFor(fresh)
            if (!saveVerifiedState(context, prefs, verifiedKeys(context, prefs) + confirmedAliases,
                    FirewallUtils.loadActivePackages(prefs) + confirmedAliases,
                    newPending = pending(prefs) - fresh)) {
                fresh.forEach { errors[it] = "Could not persist network verification [POLICY_STORE_FAILED]" }
                fresh.clear()
            }
            val failedAliases = aliasesFor(observations.filterValues { !it.success }.keys + targets.unknown)
            ManualFirewallState.invalidateVerification(prefs, failedAliases)
            if (!prefs.edit().putStringSet(MainActivity.KEY_ACTIVE_PACKAGES,
                    FirewallUtils.loadActivePackages(prefs) - failedAliases).commit()) {
                (observations.keys + targets.unknown).forEach { errors[it] = "Could not invalidate network evidence [POLICY_STORE_FAILED]" }
                return@withLock emptySet<String>()
            }
            if (observations.values.any { "[UID_CHAIN_READBACK]" in it.error })
                ManualFirewallState.invalidateVerification(prefs, ManualFirewallState.verifiedKeys(prefs))
            // Only persisted acquisition debt can authorize another deny attempt. Invalidating
            // a completed owner's cached evidence never creates new mutation authority.
            if (observations.values.any { "[UID_CHAIN_READBACK]" in it.error }) return@withLock emptySet<String>()
            val acquisition = FreezeFirewallPolicy.acquisitionCandidates(targets.frozen, pending(prefs), fresh)
            val outsideOwners = owners(prefs) - targets.frozen - releases(prefs)
            if (acquisition.isNotEmpty() && outsideOwners.isNotEmpty() && PerUidFirewall.chainEnabled(context) != true) {
                val allOwners = owners(prefs) - releases(prefs)
                invalidateEvidence(context, prefs, aliasesFor(allOwners))
                considered.addAll(allOwners)
                (allOwners + acquisition - targets.unknown).forEach {
                    errors[it] = "Confirm all owned package states before shared chain recovery [UID_CHAIN_READBACK]"
                }
                return@withLock emptySet<String>()
            }
            acquisition
        }
        if (acquire.isNotEmpty()) {
            checked.addAll(acquire)
            val applied = onTransition(context, acquire, true)
            acquire.forEach { key ->
                if (key in applied) errors[key] = applied.getValue(key) else errors.remove(key)
            }
            FirewallUtils.stateLock.withLock {
                val prefs = prefs(context)
                fresh.addAll((acquire - applied.keys).intersect(owners(prefs)).intersect(verifiedKeys(context, prefs)))
            }
        }
        val result = FirewallUtils.stateLock.withLock {
            val prefs = prefs(context)
            val remaining = tracked(context).intersect(considered)
            val verified = fresh.intersect(owners(prefs)).intersect(verifiedKeys(context, prefs)) - releases(prefs)
            ManualFirewallState.recordFreshVerification(prefs, boot(context), verified)
            FreezeFirewallReconcileResult(checked.size, verified.size, (remaining - verified).size,
                (original - remaining).size, errors.filterKeys { it in remaining }.toMap())
        }
        if (previousActive != activeKeys(context)) FirewallUtils.notifyProfileSurfaces(context)
        result
    }

    private suspend fun verifyOwned(context: Context, keys: Set<String>): Map<String, PerUidFirewall.RuleOutcome> {
        val ordered = keys.toList()
        val results = PerUidFirewall.verifyOwnedRules(context, ordered)
        return ordered.mapIndexed { index, key -> key to results.getOrElse(index) {
            PerUidFirewall.RuleOutcome(false, "No network verification result [UID_READBACK_UNAVAILABLE]")
        } }.toMap()
    }

    private fun invalidateEvidence(context: Context, prefs: SharedPreferences, aliases: Set<String>): Boolean {
        val active = FirewallUtils.loadActivePackages(prefs)
        // Clearing an automatic observation must not manufacture a missing manual rule and
        // acquire a new freeze owner for a UID already protected by an independent manual claim.
        val manual = ManualFirewallState.verifiedKeys(prefs).intersect(active)
        return saveVerifiedState(context, prefs, verifiedKeys(context, prefs) - aliases, active - (aliases - manual))
    }

    /** An explicit Home action revokes this app's automatic and manual block, not the global firewall. */
    suspend fun disableExplicitly(context: Context, pkg: String): String? = withContext(Dispatchers.IO) {
        FirewallUtils.stateLock.withLock {
            if (group(context, pkg).any { it in PrivacyEnforcementCoordinator.trackedLockdownKeys(context) })
                return@withLock "Release privacy lockdown before removing this app's network block"
            val prefs = prefs(context)
            if (!prepareBoot(prefs, boot(context)))
                return@withLock "Could not persist automatic reboot recovery [POLICY_STORE_FAILED]"
            val active = FirewallUtils.loadActivePackages(prefs)
            if (pkg !in active && pkg !in owners(prefs) && pkg !in pending(prefs) && pkg !in releases(prefs) &&
                pkg !in ManualFirewallState.pendingBlocks(prefs) && pkg !in ManualFirewallState.pendingAllows(prefs) &&
                pkg !in manualTargets(context, prefs, effective = false))
                return@withLock null
            val aliases = group(context, pkg)
            val oldOwners = owners(prefs)
            val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()
            val whitelist = FirewallUtils.firewallMode(prefs) == FirewallMode.WHITELIST
            val otherProtected = (aliases - pkg).any { it in oldOwners ||
                (FirewallUtils.loadFirewallEnabled(prefs) && if (whitelist) it in active && it !in selected else it in selected) }
            if (otherProtected) return@withLock "Another app sharing this UID has an active firewall rule. Disable that rule first."
            // Persist the user override before any mutation. Ownership stays until restoration
            // verifies, while a delayed automatic event may only retry this release.
            if (!prefs.edit().putStringSet(KEY_RELEASES, releases(prefs) + pkg)
                    .putStringSet(KEY_VERIFIED, verifiedKeys(context, prefs) - aliases)
                    .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, active - aliases)
                    .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis()).commit())
                return@withLock "Could not persist firewall removal intent"
            ManualFirewallState.recordRequest(prefs, emptySet(), aliases)
            unsupported(context)?.let { return@withLock it }
            val result = PerUidFirewall.setRules(context, listOf(pkg to PerUidFirewall.RULE_DEFAULT)).single()
            if (!result.success) return@withLock result.error
            val remaining = oldOwners - pkg
            ManualFirewallState.recordResults(prefs, emptySet(), aliases, emptySet(), aliases)
            val next = if (whitelist) selected + pkg else selected - pkg
            val after = active - aliases
            val currentBoot = boot(context)
            if (currentBoot < 0) return@withLock "Could not identify this boot; firewall removal cleanup remains pending"
            if (!prefs.edit().putStringSet(KEY_OWNERS, remaining)
                    .putStringSet(KEY_PENDING, pending(prefs) - pkg)
                    .putStringSet(KEY_RELEASES, releases(prefs) - pkg)
                    .putInt(KEY_BOOT, currentBoot)
                    .putStringSet(KEY_VERIFIED, verifiedKeys(context, prefs) - aliases)
                    .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, after)
                    .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
                    .putStringSet(MainActivity.KEY_SELECTED_APPS, next)
                    .putInt(MainActivity.KEY_SELECTED_COUNT, next.size)
                    .remove(MainActivity.KEY_ACTIVE_PROFILE_ID).commit()) return@withLock "Could not save firewall removal"
            if (!FirewallUtils.loadFirewallEnabled(prefs) && remaining.isEmpty() && after.isEmpty() &&
                PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isEmpty() && !PerUidFirewall.setChainEnabled(context, false)) {
                // The per-app rule has been removed. Never reacquire it after an explicit user override.
                return@withLock PerUidFirewall.lastError.ifBlank { "Firewall chain cleanup could not be verified" }
            }
            FirewallUtils.notifyProfileSurfaces(context)
            null
        }
    }
}
