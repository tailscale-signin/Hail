package com.aistra.hail.utils

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.InputEvent
import android.view.KeyEvent
import androidx.annotation.RequiresApi
import com.aistra.hail.BuildConfig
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

        fun applications(includeRetained: Boolean = false): List<ApplicationInfo> {
            val queryFlags = if (includeRetained) retainedFlags else flags
            val entries = if (HTarget.P) {
                val slice = HiddenApiBypass.invoke(pm.javaClass, pm, "getInstalledApplications", queryFlags, user)
                HiddenApiBypass.invoke(Class.forName("android.content.pm.BaseParceledListSlice"), slice, "getList")
            } else {
                val slice = pm.javaClass.getMethod("getInstalledApplications", flagType, Int::class.java).invoke(pm, queryFlags, user)
                slice.javaClass.getMethod("getList").invoke(slice)
            }
            return (entries as List<*>).filterIsInstance<ApplicationInfo>()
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

    /** Android accepts a package array; retain its individual refusals and verify every accepted target. */
    fun setAppsSuspended(packages: List<String>, suspended: Boolean, trace: DecisionTrace?,
                         onFailure: (String, Exception) -> Unit, checkActive: () -> Unit = {}): Set<String> {
        require(packages.size in 1..64 && packages.distinct().size == packages.size)
        if (!HTarget.N) return emptySet()
        checkActive()
        val pm: Any
        val refused: Set<String>
        try {
            pm = asInterface("android.content.pm.IPackageManager", "package")
            val names = packages.toTypedArray()
            val response = when {
                HTarget.U -> runCatching {
                    HiddenApiBypass.invoke(
                        pm::class.java,
                        pm,
                        "setPackagesSuspendedAsUser",
                        names,
                        suspended,
                        null,
                        null,
                        if (suspended) suspendDialogInfo else null,
                        0,
                        callerPackage,
                        HPackages.myUserId /*suspendingUserId*/,
                        HPackages.myUserId /*targetUserId*/
                    )
                }.getOrElse {
                    if (it is NoSuchMethodException) setPackagesSuspendedAsUserSinceQ(pm, names, suspended)
                    else throw it
                }

                HTarget.Q -> runCatching {
                    setPackagesSuspendedAsUserSinceQ(pm, names, suspended)
                }.getOrElse {
                    if (it is NoSuchMethodException) setPackagesSuspendedAsUserSinceP(pm, names, suspended)
                    else throw it
                }

                HTarget.P -> setPackagesSuspendedAsUserSinceP(pm, names, suspended)

                HTarget.N -> pm::class.java.getMethod(
                    "setPackagesSuspendedAsUser", Array<String>::class.java, Boolean::class.java, Int::class.java
                ).invoke(pm, names, suspended, HPackages.myUserId)

                else -> return emptySet()
            }
            check(response is Array<*> && response.all { it is String && it in packages }) {
                "Android returned an unrecognized suspension result; inspect state before retrying"
            }
            refused = response.filterIsInstance<String>().toSet()
            trace?.event("bulk_write", null, "method" to "IPackageManager.setPackagesSuspendedAsUser",
                "size" to packages.size, "refused" to refused.size, "suspended" to suspended)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // A submitted mutation may have reached Android. Never replay it on an uncertain reply.
            packages.forEach { onFailure(it, error) }
            return emptySet()
        }
        val reader = Packages(pm)
        val activity by lazy { runCatching { asInterface("android.app.IActivityManager", Context.ACTIVITY_SERVICE) } }
        val stopMethod by lazy { activity.getOrThrow().javaClass.getMethod(
            "forceStopPackage", String::class.java, Int::class.java) }
        val verified = linkedSetOf<String>()
        for (pkg in packages) {
            checkActive()
            try {
                check(pkg !in refused) { "Android refused to change suspension for $pkg" }
                val info = reader.application(pkg)
                val reached = info != null && (info.flags and ApplicationInfo.FLAG_SUSPENDED != 0) == suspended
                trace?.event("readback", pkg, "reader" to "Shizuku IPackageManager", "suspended" to suspended,
                    "verified" to reached)
                check(reached) { "Android suspension state could not be verified for $pkg" }
                if (suspended) {
                    val stopped = runCatching {
                        val am = activity.getOrThrow()
                        if (HTarget.P) HiddenApiBypass.invoke(am.javaClass, am, "forceStopPackage", pkg, HPackages.myUserId)
                        else stopMethod.invoke(am, pkg, HPackages.myUserId)
                    }.onFailure { trace?.error("force_stop_failed", pkg, it) }.isSuccess
                    trace?.event("force_stop", pkg, "succeeded" to stopped)
                }
                verified += pkg
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onFailure(pkg, error)
            }
        }
        return verified
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun setPackagesSuspendedAsUserSinceQ(pm: Any, packages: Array<String>, suspended: Boolean): Any =
        HiddenApiBypass.invoke(
            pm::class.java,
            pm,
            "setPackagesSuspendedAsUser",
            packages,
            suspended,
            null,
            null,
            if (suspended) suspendDialogInfo else null,
            callerPackage,
            HPackages.myUserId
        )

    @RequiresApi(Build.VERSION_CODES.P)
    private fun setPackagesSuspendedAsUserSinceP(pm: Any, packages: Array<String>, suspended: Boolean): Any =
        HiddenApiBypass.invoke(
            pm::class.java,
            pm,
            "setPackagesSuspendedAsUser",
            packages,
            suspended,
            null,
            null,
            null /*dialogMessage*/,
            callerPackage,
            HPackages.myUserId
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

    suspend fun execute(command: String): Pair<Int, String?> =
        ShizukuCommandClient.execute(listOf("/system/bin/sh", "-c", command)).asPair()
}
