package com.aistra.hail.utils

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.os.UserManager
import android.view.InputEvent
import android.view.KeyEvent
import androidx.annotation.RequiresApi
import com.aistra.hail.BuildConfig
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.shizuku.PackageCommands
import kotlinx.coroutines.CancellationException
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.util.concurrent.atomic.AtomicLong

object HShizuku {
    val isRoot get() = Shizuku.getUid() == 0
    private val callerPackage get() = if (isRoot) BuildConfig.APPLICATION_ID else "com.android.shell"

    private fun asInterface(className: String, original: IBinder): Any = Class.forName("$className\$Stub").run {
        if (HTarget.P) HiddenApiBypass.invoke(this, null, "asInterface", ShizukuBinderWrapper(original))
        else getMethod("asInterface", IBinder::class.java).invoke(null, ShizukuBinderWrapper(original))
    }

    private fun asInterface(className: String, serviceName: String): Any =
        asInterface(className, SystemServiceHelper.getSystemService(serviceName))

    private data class CachedPackages(val server: IBinder, val epoch: Long, val service: Packages)
    private data class CachedActivityManager(val server: IBinder, val epoch: Long, val service: Any)
    private val serviceEpoch = AtomicLong()
    @Volatile private var cachedPackages: CachedPackages? = null
    @Volatile private var cachedActivityManager: CachedActivityManager? = null

    /** Proxies are reusable; package observations remain fresh and operation-scoped.
     * Do not hold a monitor over Binder discovery: a main-thread death callback must never wait.
     */
    internal fun packageService(): Packages {
        val epoch = serviceEpoch.get()
        val server = requireNotNull(Shizuku.getBinder())
        check(server.isBinderAlive) { "Shizuku is disconnected" }
        cachedPackages?.takeIf { it.server == server && it.epoch == epoch }?.let { return it.service }
        return Packages().also {
            check(serviceEpoch.get() == epoch && Shizuku.getBinder() == server) { "Shizuku connection changed" }
            cachedPackages = CachedPackages(server, epoch, it)
        }
    }

    private fun activityManager(): Any {
        val epoch = serviceEpoch.get()
        val server = requireNotNull(Shizuku.getBinder())
        check(server.isBinderAlive) { "Shizuku is disconnected" }
        cachedActivityManager?.takeIf { it.server == server && it.epoch == epoch }?.let { return it.service }
        return asInterface("android.app.IActivityManager", Context.ACTIVITY_SERVICE).also {
            check(serviceEpoch.get() == epoch && Shizuku.getBinder() == server) { "Shizuku connection changed" }
            cachedActivityManager = CachedActivityManager(server, epoch, it)
        }
    }

    internal fun invalidateCachedServices() {
        serviceEpoch.incrementAndGet()
        cachedPackages = null
        cachedActivityManager = null
    }

    val lockScreen
        get() = runCatching {
            val input = asInterface("android.hardware.input.IInputManager", Context.INPUT_SERVICE)
            val inject = input::class.java.getMethod(
                "injectInputEvent", InputEvent::class.java, Int::class.java
            )
            val now = SystemClock.uptimeMillis()
            inject.invoke(
                input, KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_POWER, 0), 0
            )
            inject.invoke(
                input, KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_POWER, 0), 0
            )
            true
        }.getOrElse {
            HLog.e(it)
            false
        }

    fun forceStopApp(packageName: String, trace: DecisionTrace? = null): Boolean = runCatching {
        activityManager().let {
            if (HTarget.P) HiddenApiBypass.invoke(
                it::class.java, it, "forceStopPackage", packageName, HPackages.myUserId
            ) else it::class.java.getMethod(
                "forceStopPackage", String::class.java, Int::class.java
            ).invoke(
                it, packageName, HPackages.myUserId
            )
        }
        true
    }.getOrElse {
        trace?.error("force_stop_failed", packageName, it)
        HLog.e(it)
        false
    }

    fun isAuthorized(trace: DecisionTrace? = null) = runCatching {
        val connected = Shizuku.pingBinder()
        val granted = connected && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        trace?.event("permission", null, "service" to "Shizuku", "binderAlive" to connected,
            "granted" to granted, "serviceUid" to if (granted) runCatching { Shizuku.getUid() }.getOrNull() else null)
        granted
    }.onFailure { trace?.error("permission_check_failed", null, it) }.getOrDefault(false)

    class Packages internal constructor(private val pm: Any) {
        constructor() : this(asInterface("android.content.pm.IPackageManager", "package"))
        private val flagType = if (HTarget.T) Long::class.javaPrimitiveType!! else Int::class.javaPrimitiveType!!
        // Installed for this user, including apps with disabled launcher components.
        private val flags: Any = if (HTarget.T) HPackages.INSTALLED_FOR_USER.toLong() else HPackages.INSTALLED_FOR_USER
        private val retainedFlags: Any = (HPackages.INSTALLED_FOR_USER or PackageManager.MATCH_UNINSTALLED_PACKAGES).let {
            if (HTarget.T) it.toLong() else it
        }
        private val user = HPackages.myUserId
        private val getSetting by lazy { pm.javaClass.getMethod("getApplicationEnabledSetting", String::class.java, Int::class.java) }
        private val setSetting by lazy { pm.javaClass.getMethod(
            "setApplicationEnabledSetting", String::class.java, Int::class.java, Int::class.java,
            Int::class.java, String::class.java
        ) }
        @Volatile private var batchUsable = HTarget.T
        val disableSetting by lazy {
            if (isRoot) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        }

        fun setting(pkg: String) = getSetting.invoke(pm, pkg, user) as Int

        fun application(pkg: String, includeRetained: Boolean = false): ApplicationInfo? {
            val queryFlags = if (includeRetained) retainedFlags else flags
            val result = if (HTarget.P) HiddenApiBypass.invoke(pm.javaClass, pm, "getApplicationInfo", pkg, queryFlags, user)
            else pm.javaClass.getMethod("getApplicationInfo", String::class.java, flagType, Int::class.java)
                .invoke(pm, pkg, queryFlags, user)
            return result as? ApplicationInfo
        }

        fun find(pkg: String): HPackages.UserPackage? {
            val installed = application(pkg)
            val info = installed ?: application(pkg, includeRetained = true) ?: return null
            // Like upstream, retained system packages can still have a per-user enabled override.
            // Reading or changing that override does not install the package for this user.
            return HPackages.UserPackage(info,
                installed != null || info.flags and ApplicationInfo.FLAG_INSTALLED != 0, setting(pkg))
        }

        fun applications(includeRetained: Boolean = false): List<ApplicationInfo> = PrivilegedInventory.call {
            val queryFlags = if (includeRetained) retainedFlags else flags
            val result = if (HTarget.P)
                HiddenApiBypass.invoke(pm.javaClass, pm, "getInstalledApplications", queryFlags, user)
            else pm.javaClass.getMethod("getInstalledApplications", flagType, Int::class.java).invoke(pm, queryFlags, user)
            val entries = PrivilegedInventory.list(result) { slice ->
                if (HTarget.P) HiddenApiBypass.invoke(slice.javaClass, slice, "getList")
                else slice.javaClass.getMethod("getList").invoke(slice)
            }
            check(entries.all { it is ApplicationInfo }) { "Privileged application inventory has an incompatible entry type" }
            entries.filterIsInstance<ApplicationInfo>()
        }

        fun setDisabled(packages: List<String>, disabled: Boolean, singleWrites: Set<String>, trace: DecisionTrace?,
                        onFailure: (String, Exception) -> Unit): Set<String> {
            val target = if (disabled) disableSetting else PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            // Shell-restricted starting states are submitted separately, so they cannot reject an ordinary batch.
            val group = if (batchUsable && packages.size > 1) packages.filterNot(singleWrites::contains) else emptyList()
            val attempted = if (group.size > 1) group.toHashSet() else emptySet()
            val applied = if (attempted.isNotEmpty() && HTarget.T) try {
                trace?.event("bulk_write", null, "size" to group.size, "requestedSetting" to target)
                for (pkg in group) trace?.event("android_call", pkg, "method" to "IPackageManager.setComponentEnabledSettings",
                    "requestedSetting" to target, "callingPackage" to BuildConfig.APPLICATION_ID, "user" to user)
                BatchApi.write(pm, group, target, user)
                true
            } catch (e: Exception) {
                trace?.error("bulk_write_fallback", null, e)
                if (e is NoSuchMethodException || e is IllegalAccessException) batchUsable = false
                false
            } else false

            val verified = linkedSetOf<String>()
            for (pkg in packages) {
                try {
                    // Verify the group even when Android returned normally. An OEM can ignore a write.
                    val inGroup = pkg in attempted
                    val observed = if (inGroup) runCatching { setting(pkg) }
                        .onFailure { trace?.error("bulk_readback_failed", pkg, it) }.getOrNull() else null
                    val actual = if (observed == target) {
                        if (!applied) trace?.event("write_reconciled", pkg, "observedSetting" to observed)
                        target
                    } else {
                        if (applied && inGroup) trace?.event("bulk_readback_retry", pkg,
                            "observedSetting" to observed, "requestedSetting" to target)
                        trace?.event("android_call", pkg, "method" to "IPackageManager.setApplicationEnabledSetting",
                            "requestedSetting" to target, "callingPackage" to BuildConfig.APPLICATION_ID, "user" to user)
                        setSetting.invoke(pm, pkg, target, 0, user, BuildConfig.APPLICATION_ID)
                        setting(pkg)
                    }
                    trace?.event("readback", pkg, "reader" to "Shizuku IPackageManager", "observedSetting" to actual,
                        "verified" to (actual == target))
                    if (actual == target) verified.add(pkg)
                    else onFailure(pkg, IllegalStateException("Android reported enabled setting $actual after requesting $target"))
                } catch (e: Exception) {
                    onFailure(pkg, e)
                    if (trace != null) runCatching { setting(pkg) }.onSuccess { actual ->
                        trace.event("readback", pkg, "reader" to "Shizuku IPackageManager", "observedSetting" to actual,
                            "backendAccepted" to false)
                    }.onFailure { trace.error("readback_failed", pkg, it) }
                }
            }
            return verified
        }

    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object BatchApi {
        fun write(pm: Any, packages: List<String>, target: Int, user: Int) {
            val type = PackageManager.ComponentEnabledSetting::class.java
            val settings = packages.map { HiddenApiBypass.newInstance(type, it, target, 0) }
            HiddenApiBypass.invoke(pm.javaClass, pm, "setComponentEnabledSettings", settings, user, BuildConfig.APPLICATION_ID)
        }
    }

    fun setAppHidden(packageName: String, hidden: Boolean, trace: DecisionTrace? = null): Boolean {
        if (HPackages.getApplicationInfoOrNull(packageName) == null) {
            trace?.skipped(packageName, "Backend requires application metadata")
            return false
        }
        return runCatching {
            val pm = asInterface("android.content.pm.IPackageManager", "package")
            pm::class.java.getMethod(
                "setApplicationHiddenSettingAsUser", String::class.java, Boolean::class.java, Int::class.java
            ).invoke(pm, packageName, hidden, HPackages.myUserId) as Boolean
        }.getOrElse {
            trace?.error("android_error", packageName, it)
            HLog.e(it)
            false
        }.also { accepted ->
            if (accepted && hidden) {
                val stopped = forceStopApp(packageName, trace)
                trace?.event("force_stop", packageName, "succeeded" to stopped)
            }
        }
    }

    fun setAppSuspended(packageName: String, suspended: Boolean, trace: DecisionTrace? = null): Boolean =
        packageName in setAppsSuspended(listOf(packageName), suspended, trace, { pkg, error ->
            trace?.error("android_error", pkg, error)
            HLog.e(error)
        })

    /** Capabilities are request-scoped; no denial or allowance survives a server/package/user change. */
    internal fun suspensionCapabilities(packages: List<String>, trace: DecisionTrace? = null): Map<String, SuspensionCapability> =
        try {
            suspensionCapabilities(asInterface("android.content.pm.IPackageManager", "package"), packages, trace)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            trace?.error("suspension_capability_failed", null, error)
            packages.associateWith { SuspensionCapability.UNKNOWN }
        }

    private fun suspensionCapabilities(pm: Any, packages: List<String>, trace: DecisionTrace?): Map<String, SuspensionCapability> {
        val restrictions = try {
            val manager = requireNotNull(app.getSystemService(UserManager::class.java)) {
                "Android user policy service is unavailable"
            }
            listOf(UserManager.DISALLOW_APPS_CONTROL, UserManager.DISALLOW_UNINSTALL_APPS)
                .filter(manager::hasUserRestriction)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            trace?.error("suspension_user_policy_failed", null, error)
            return packages.associateWith { SuspensionCapability.UNKNOWN }
        }
        if (restrictions.isNotEmpty()) {
            trace?.event("suspension_capability", null, "status" to "USER_RESTRICTION",
                "restrictions" to restrictions.joinToString(","), "packages" to packages.size)
            return packages.associateWith { SuspensionCapability.USER_RESTRICTED }
        }
        val response = if (HTarget.P) HiddenApiBypass.invoke(pm.javaClass, pm,
            "getUnsuspendablePackagesForUser", packages.toTypedArray(), HPackages.myUserId)
        else pm.javaClass.getMethod("getUnsuspendablePackagesForUser", Array<String>::class.java, Int::class.java)
            .invoke(pm, packages.toTypedArray(), HPackages.myUserId)
        check(response is Array<*> && response.all { it is String && it in packages }) {
            "Android returned an unrecognized suspension capability result"
        }
        val protected = response.filterIsInstance<String>().toSet()
        trace?.event("suspension_capability", null, "status" to "VERIFIED", "packages" to packages.size,
            "allowed" to packages.size - protected.size, "protected" to protected.size)
        return packages.associateWith {
            if (it in protected) SuspensionCapability.PROTECTED else SuspensionCapability.ALLOWED
        }
    }

    /** Verify fresh state and isolate explicit OEM bulk refusals, without replaying uncertain writes. */
    fun setAppsSuspended(packages: List<String>, suspended: Boolean, trace: DecisionTrace?,
                         onFailure: (String, Exception) -> Unit, checkActive: () -> Unit = {}): Set<String> {
        require(packages.size in 1..64 && packages.distinct().size == packages.size)
        if (!HTarget.N) return emptySet()
        checkActive()
        val pm: Any
        val server: IBinder
        val epoch: Long
        val caller: String
        val user = HPackages.myUserId
        try {
            check(isAuthorized(trace)) { "Authorized Shizuku package service unavailable" }
            server = requireNotNull(Shizuku.getBinder())
            epoch = serviceEpoch.get()
            caller = callerPackage
            pm = asInterface("android.content.pm.IPackageManager", "package")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            packages.forEach { onFailure(it, error) }
            return emptySet()
        }
        fun checkConnection() {
            checkActive()
            check(server.isBinderAlive && Shizuku.getBinder() == server && serviceEpoch.get() == epoch) {
                "Shizuku connection changed during suspension"
            }
        }
        val capabilities = if (!suspended) emptyMap() else try {
            checkConnection()
            suspensionCapabilities(pm, packages, trace)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            trace?.error("suspension_capability_failed", null, error)
            packages.associateWith { SuspensionCapability.UNKNOWN }
        }
        val reader = Packages(pm)
        val result = SuspensionRecovery.run(packages, suspended, capabilities,
            write = { targets ->
                checkConnection()
                trace?.event("suspension_call", null, "size" to targets.size,
                    "callingPackage" to caller, "user" to user, "suspended" to suspended)
                val response = writeSuspension(pm, targets.toTypedArray(), suspended, caller, user)
                check(response is Array<*> && response.all { it is String && it in targets }) {
                    "Android returned an unrecognized suspension result; inspect state before retrying"
                }
                response.filterIsInstance<String>().toSet().also { refused ->
                    trace?.event("bulk_write", null, "method" to "IPackageManager.setPackagesSuspendedAsUser",
                        "size" to targets.size, "refused" to refused.size, "suspended" to suspended)
                }
            },
            observe = { pkg ->
                checkConnection()
                val info = reader.application(pkg)
                val observed = when {
                    info == null -> SuspensionObservation.NOT_INSTALLED
                    !PackageReadbackIdentity.matches(pkg, info.packageName, info.uid, user) -> SuspensionObservation.UNKNOWN
                    info.flags and ApplicationInfo.FLAG_SUSPENDED != 0 -> SuspensionObservation.SUSPENDED
                    else -> SuspensionObservation.UNSUSPENDED
                }
                trace?.event("readback", pkg, "reader" to "Shizuku IPackageManager", "suspended" to suspended,
                    "observedState" to observed.name,
                    "verified" to (observed == if (suspended) SuspensionObservation.SUSPENDED else SuspensionObservation.UNSUSPENDED))
                observed
            }, checkActive = checkActive,
            onRetry = { pkg -> trace?.event("suspension_singleton_retry", pkg,
                "reason" to "Explicit bulk refusal with verified capability and unchanged state") })
        for (pkg in result.verified) {
            checkActive()
            if (suspended) {
                try {
                    checkConnection()
                    val stopped = forceStopApp(pkg, trace)
                    trace?.event("force_stop", pkg, "succeeded" to stopped)
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) {
                    // The verified suspension remains real if a later best-effort stop loses Binder.
                    trace?.error("force_stop_failed", pkg, error)
                }
            }
        }
        result.failures.forEach { (pkg, error) ->
            trace?.event("suspension_failure", pkg, "category" to error.category,
                "disableFallbackEligible" to error.mayUseRequestedDisable)
            onFailure(pkg, error)
        }
        return result.verified
    }

    private fun writeSuspension(pm: Any, names: Array<String>, suspended: Boolean, caller: String, user: Int): Any? = when {
        HTarget.U -> try {
            HiddenApiBypass.invoke(pm.javaClass, pm, "setPackagesSuspendedAsUser", names, suspended,
                null, null, if (suspended) suspendDialogInfo else null, 0, caller, user, user)
        } catch (error: NoSuchMethodException) {
            setPackagesSuspendedAsUserSinceQ(pm, names, suspended, caller, user)
        }
        HTarget.Q -> try {
            setPackagesSuspendedAsUserSinceQ(pm, names, suspended, caller, user)
        } catch (error: NoSuchMethodException) {
            setPackagesSuspendedAsUserSinceP(pm, names, suspended, caller, user)
        }
        HTarget.P -> setPackagesSuspendedAsUserSinceP(pm, names, suspended, caller, user)
        else -> pm.javaClass.getMethod("setPackagesSuspendedAsUser", Array<String>::class.java,
            Boolean::class.java, Int::class.java).invoke(pm, names, suspended, user)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun setPackagesSuspendedAsUserSinceQ(pm: Any, packages: Array<String>, suspended: Boolean, caller: String, user: Int): Any =
        HiddenApiBypass.invoke(
            pm::class.java,
            pm,
            "setPackagesSuspendedAsUser",
            packages,
            suspended,
            null,
            null,
            if (suspended) suspendDialogInfo else null,
            caller,
            user
        )

    @RequiresApi(Build.VERSION_CODES.P)
    private fun setPackagesSuspendedAsUserSinceP(pm: Any, packages: Array<String>, suspended: Boolean, caller: String, user: Int): Any =
        HiddenApiBypass.invoke(
            pm::class.java,
            pm,
            "setPackagesSuspendedAsUser",
            packages,
            suspended,
            null,
            null,
            null /*dialogMessage*/,
            caller,
            user
        )

    private val suspendDialogInfo: Any
        @RequiresApi(Build.VERSION_CODES.Q) @SuppressLint("PrivateApi") get() = HiddenApiBypass.newInstance(
            Class.forName("android.content.pm.SuspendDialogInfo\$Builder")
        ).let {
            HiddenApiBypass.invoke(it::class.java, it, "setNeutralButtonAction", 1 /*BUTTON_ACTION_UNSUSPEND*/)
            HiddenApiBypass.invoke(it::class.java, it, "build")
        }

    suspend fun uninstallApp(packageName: String): Boolean =
        ShizukuCommandClient.execute(PackageCommands.uninstall(packageName, HPackages.myUserId)).exitCode == 0

    suspend fun reinstallApp(packageName: String): Boolean =
        ShizukuCommandClient.execute(PackageCommands.reinstall(packageName, HPackages.myUserId)).exitCode == 0

}
