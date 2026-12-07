package com.aistra.hail.firewall.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.shell.ShellExecutorProvider
import com.aistra.hail.firewall.trackers.ui.TrackerDetailsDialog
import com.aistra.hail.firewall.utils.AppIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

object AppInfoDialog {

    fun show(context: Context, owner: LifecycleOwner, packageName: String, appName: String, userId: Int = 0) {
        // PackageManager metadata here is valid only for Hail's own Android user.
        val packageInfo = if (userId == android.os.Process.myUid() / 100000) runCatching {
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        }.getOrNull() else null
        TrackerDetailsDialog.show(context, packageName, userId, appName, owner = owner,
            extraInfo = packageInfo?.let { buildMeta(context, it) },
            onOpenSettings = { openDetails(context, owner, packageName, userId) })
    }

    private fun openDetails(context: Context, owner: LifecycleOwner, packageName: String, userId: Int) {
        if (userId == android.os.Process.myUid() / 100000) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
            return
        }
        owner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ShellExecutorProvider.forContext(context)
                        .exec("am start --user $userId -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$packageName")
                }.getOrNull()
            }
            if (result?.success != true || result.stdout.contains("Error")) {
                Toast.makeText(context, R.string.hail_fw_app_info_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun buildMeta(context: Context, packageInfo: PackageInfo?): String {
        if (packageInfo == null) return context.getString(R.string.hail_fw_app_info_unavailable)

        val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)
        val lines = mutableListOf<String>()

        val version = packageInfo.versionName
        if (!version.isNullOrBlank()) {
            lines.add(context.getString(R.string.hail_fw_app_info_version, version))
        }
        lines.add(
            context.getString(
                R.string.hail_fw_app_info_installed,
                dateFormat.format(Date(packageInfo.firstInstallTime))
            )
        )
        if (packageInfo.lastUpdateTime > packageInfo.firstInstallTime) {
            lines.add(
                context.getString(
                    R.string.hail_fw_app_info_updated,
                    dateFormat.format(Date(packageInfo.lastUpdateTime))
                )
            )
        }
        packageInfo.applicationInfo?.let { appInfo ->
            lines.add(context.getString(R.string.hail_fw_app_info_uid, appInfo.uid))
            lines.add(context.getString(R.string.hail_fw_app_info_sdk, appInfo.targetSdkVersion, appInfo.minSdkVersion))
        }

        val hasInternet = packageInfo.requestedPermissions
            ?.contains(android.Manifest.permission.INTERNET) == true
        lines.add(
            context.getString(
                if (hasInternet) R.string.hail_fw_app_info_internet_yes else R.string.hail_fw_app_info_internet_no
            )
        )

        if (hasInternet && packageInfo.applicationInfo?.let { AppIds.isBlockable(it.uid) } == false) {
            lines.add(context.getString(R.string.hail_fw_app_unsupported_system_uid))
        }

        return lines.joinToString("\n")
    }
}
