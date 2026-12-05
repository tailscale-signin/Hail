package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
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

    /** Used by Home; pending intent alone is never a red shield. */
    fun activeKeys(context: Context): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptySet()
        val prefs = prefs(context)
        val verified = verifiedKeys(context, prefs)
        if (!FirewallUtils.loadFirewallEnabled(prefs)) return verified
        val currentBoot = boot(context)
        val manual = if (currentBoot >= 0 && prefs.getInt(ManualFirewallState.KEY_BOOT, -2) == currentBoot)
            ManualFirewallState.verifiedKeys(prefs) else emptySet()
        // The active list excludes temporary foreground leases; selections and pending intent
        // do not constitute verified enforcement, including after an app upgrade or reboot.
        return verified + manual.intersect(FirewallUtils.loadActivePackages(prefs))
    }

    private fun saveVerifiedState(context: Context, prefs: SharedPreferences, verified: Set<String>, active: Set<String>,
                                  newOwners: Set<String>? = null): Boolean {
        val currentBoot = boot(context)
        if (currentBoot < 0) return false
        return prefs.edit()
            .apply { newOwners?.let { putStringSet(KEY_OWNERS, it.toSet()) } }
            .putInt(KEY_BOOT, currentBoot)
            .putStringSet(KEY_VERIFIED, verified.toSet())
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, active.toSet())
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
            .commit()
    }

    private suspend fun group(context: Context, key: String): Set<String> =
        (PerUidFirewall.foregroundGroup(context, key) + key).toSet()

    suspend fun protectedKeys(context: Context, prefs: SharedPreferences): Set<String> =
        owners(prefs).flatMap { group(context, it) }.toSet()

    private fun unsupported(context: Context): String? = when {
        Build.VERSION.SDK_INT < 33 -> "Automatic UID firewall requires Android 13 or newer"
        WorkingMode.of(context) == WorkingMode.VPN -> "Automatic freeze firewall requires a verified UID backend (Shizuku, root or wireless debugging)"
        !FirewallUtils.checkBackendReady(context, showToast = false) -> "Firewall backend is not ready"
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
                val oldOwners = owners(prefs)
                val oldPending = pending(prefs)
                // A concurrent Home action may record a release after the snapshot above.
                // Recheck inside the common mutation lock before acquiring any deny.
                val currentPackages = remainingPackages - releases(prefs)
                val candidates = if (frozen) currentPackages else currentPackages.intersect(oldOwners + oldPending)
                if (candidates.isEmpty()) return@withLock emptyMap()
                // A pending request has not mutated the kernel and does not lock backend settings.
                // Thawing cancels it even when Shizuku is unavailable.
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
                        if (!prefs.edit().putStringSet(KEY_PENDING, (oldPending - work) + needsRule).commit())
                            return@withLock needsRule.associateWith { "Could not persist pending firewall rules" }
                        if (needsRule.isEmpty()) return@withLock emptyMap()
                        unsupported(context)?.let { detail -> return@withLock needsRule.associateWith { detail } }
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
        val manual = manualTargets(context, prefs)
        val eligible = packages.filterTo(linkedSetOf()) { pkg ->
            val aliases = groups.getValue(pkg)
            val implicitEligible = !frozen || PerUidFirewall.resolveUidChecked(context, pkg)
                ?.let { AppIds.isImplicitlyBlockable(it) } == true
            val valid = aliases.none { it == context.packageName || ShizukuPackageResolver.isShizukuPackage(context, AppKey.packageOf(it)) } &&
                PerUidFirewall.isBlockableKey(context, pkg) && implicitEligible
            if (!valid) errors[pkg] = "This UID cannot be firewalled safely"
            valid
        }
        if (frozen) {
            val acquire = eligible.filterTo(linkedSetOf()) { pkg ->
                val aliases = groups.getValue(pkg)
                // A pre-existing Hail rule must remain independently owned by the Firewall tab.
                // If another freeze owns this UID, take a separate reference for this package.
                FreezeFirewallPolicy.needsOwner(aliases, oldOwners, active)
            }
            if (acquire.isEmpty()) {
                prefs.edit().putStringSet(KEY_PENDING, pending(prefs) - packages).apply()
                return errors
            }
            if (!prefs.edit().putStringSet(KEY_OWNERS, oldOwners + acquire)
                    .putStringSet(KEY_PENDING, pending(prefs) - packages).commit()) {
                return errors + acquire.associateWith { "Could not persist automatic firewall ownership" }
            }
            if (!PerUidFirewall.setChainEnabled(context, true)) {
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
            if (!saveVerifiedState(context, prefs, verified, active)) {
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
        if (!manualEnabled && remaining.isEmpty() && active.isEmpty() && !PerUidFirewall.setChainEnabled(context, false)) {
            // Keep the last request retryable until journal/chain restoration is confirmed.
            saveOwners(prefs, oldOwners.intersect(eligible))
            eligible.forEach { errors[it] = PerUidFirewall.lastError.ifBlank { "Firewall chain cleanup could not be verified" } }
        }
        return errors
    }

    /** Only retry previously recorded ownership; never claim externally frozen or manually unblocked apps. */
    suspend fun reconcile(context: Context, frozen: Set<String>, thawed: Set<String>) {
        if (thawed.isNotEmpty()) onTransition(context, thawed, false).forEach { (key, error) -> Log.w(TAG, "$key: $error") }
        val retry = frozen.intersect(retryKeys(context))
        if (retry.isNotEmpty()) onTransition(context, retry, true).forEach { (key, error) -> Log.w(TAG, "$key: $error") }
    }

    /** An explicit Home action revokes this app's automatic and manual block, not the global firewall. */
    suspend fun disableExplicitly(context: Context, pkg: String): String? = withContext(Dispatchers.IO) {
        FirewallUtils.stateLock.withLock {
            val prefs = prefs(context)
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
            if (!prefs.edit().putStringSet(KEY_RELEASES, releases(prefs) + pkg).commit())
                return@withLock "Could not persist firewall removal intent"
            ManualFirewallState.recordRequest(prefs, emptySet(), aliases)
            if (WorkingMode.of(context) == WorkingMode.VPN) {
                // Existing VPN backend has its own application-set implementation.
                if (!FirewallUtils.checkBackendReady(context, false)) return@withLock "Firewall backend is not ready"
                val result = com.aistra.hail.firewall.shell.ShellExecutorProvider.forContext(context)
                    .exec(com.aistra.hail.firewall.firewall.FirewallCommands.unblock(pkg))
                if (!result.isEffectivelySuccess) return@withLock result.stderr.ifBlank { "Firewall removal could not be verified" }
            } else {
                unsupported(context)?.let { return@withLock it }
                val result = PerUidFirewall.setRules(context, listOf(pkg to PerUidFirewall.RULE_DEFAULT)).single()
                if (!result.success) return@withLock result.error
            }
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
            if (WorkingMode.of(context) != WorkingMode.VPN && !FirewallUtils.loadFirewallEnabled(prefs) &&
                remaining.isEmpty() && after.isEmpty() && !PerUidFirewall.setChainEnabled(context, false)) {
                // The per-app rule has been removed. Never reacquire it after an explicit user override.
                return@withLock PerUidFirewall.lastError.ifBlank { "Firewall chain cleanup could not be verified" }
            }
            FirewallUtils.notifyProfileSurfaces(context)
            null
        }
    }
}
