package com.aistra.hail.utils

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.ModeRequests
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.shared.DhizukuVariables
import org.lsposed.hiddenapibypass.HiddenApiBypass

object HDhizuku {
    private val dpm get() = requireNotNull(app.getSystemService<DevicePolicyManager>())

    fun init() {
        // A revoked grant or an uninstalled owner must not prevent Hail from starting.
        try {
            if (HTarget.O && Dhizuku.init(app) && Dhizuku.isPermissionGranted()) setDelegatedScopes()
        } catch (error: Exception) {
            HLog.e(error)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun setDelegatedScopes(): Boolean {
        val existing = Dhizuku.getDelegatedScopes()
        val required = DevicePolicyManager.DELEGATION_PACKAGE_ACCESS
        if (required in existing) return true
        Dhizuku.setDelegatedScopes(ModeRequests.withScope(existing, required))
        return required in Dhizuku.getDelegatedScopes()
    }

    val lockScreen: Boolean
        get() = runCatching {
            dpm.lockNow()
            true
        }.getOrDefault(false)

    fun setAppHidden(packageName: String, hidden: Boolean, trace: DecisionTrace? = null): Boolean = runCatching {
        HTarget.O && dpm::class.java.getMethod(
            "setApplicationHidden",
            ComponentName::class.java,
            String::class.java,
            Boolean::class.java
        ).invoke(dpm, null, packageName, hidden) as Boolean
    }.onFailure { trace?.error("android_error", packageName, it) }.getOrDefault(false)

    fun setSuspended(packages: List<String>, suspended: Boolean, trace: DecisionTrace? = null): Set<String> = try {
        trace?.event("policy_check", null, "packageAccessSupported" to HTarget.O)
        if (HTarget.O) {
            packages.toSet() - dpm.setPackagesSuspended(null, packages.toTypedArray(), suspended).toSet()
        } else emptySet()
    } catch (e: RuntimeException) {
        trace?.error("android_error", null, e)
        HLog.e(e)
        emptySet()
    }

    @SuppressLint("PrivateApi")
    fun uninstallApp(packageName: String): Boolean = runCatching {
        val installer = app.packageManager.packageInstaller
        if (HTarget.P) HiddenApiBypass.setHiddenApiExemptions("")
        val mPackageName = installer::class.java.getDeclaredField("mInstallerPackageName")
        mPackageName.isAccessible = true
        if (mPackageName.get(installer) != DhizukuVariables.OFFICIAL_PACKAGE_NAME) {
            mPackageName.set(installer, DhizukuVariables.OFFICIAL_PACKAGE_NAME)
            val mInstaller = installer::class.java.getDeclaredField("mInstaller")
            mInstaller.isAccessible = true
            val origin = mInstaller.get(installer)
            val proxy = Class.forName("android.content.pm.IPackageInstaller\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(
                    null,
                    Dhizuku.binderWrapper(
                        origin::class.java.getMethod("asBinder").invoke(origin) as IBinder
                    )
                )
            mInstaller.set(installer, proxy)
        }
        installer.uninstall(
            packageName,
            PendingIntent.getActivity(
                app,
                0,
                Intent(),
                PendingIntent.FLAG_IMMUTABLE
            ).intentSender
        )
        true
    }.getOrDefault(false)
}