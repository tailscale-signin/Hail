package com.aistra.hail.utils

import android.os.Build
import androidx.annotation.RequiresApi
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.aistra.hail.app.HailData
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.shizuku.BoundedCommandRunner
import com.aistra.hail.shizuku.CommandLimits
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File

object HShell {
    private val userArg: String
        get() = "--user ${HPackages.myUserId}"

    fun execute(command: String, root: Boolean): Pair<Int, String?> = runCatching {
        ProcessBuilder(if (root) "su" else "sh").redirectErrorStream(true).start().run {
            outputStream.use { it.write(command.toByteArray()) }
            val output = inputStream.bufferedReader().use { it.readText() }
            waitFor() to output
        }
    }.getOrElse { 1 to it.stackTraceToString() }

    private fun execSU(command: String, isCancelled: () -> Boolean = { false }): Pair<Int, String?> = try {
        val result = BoundedCommandRunner().execute(listOf("su", "-c", command),
            CommandLimits.MAX_TIMEOUT_MS, AtomicBoolean(false), isCancelled)
        if (result.exitCode == 130 && isCancelled()) throw CancellationException("Root command cancelled")
        (if (result.exitCode == 0 && result.truncated) result.copy(exitCode = 1) else result).asPair()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        1 to error.stackTraceToString()
    }

    val checkSU get() = execSU("whoami").first == 0

    val lockScreen get() = execSU("input keyevent KEYCODE_POWER").first == 0

    private fun packageCommand(command: String, pkg: String, trace: DecisionTrace?, isCancelled: () -> Boolean = { false }): Boolean {
        val (code, message) = execSU(command, isCancelled)
        trace?.event("root_response", pkg, "exitCode" to code,
            "error" to if (code == 0) null else message?.lineSequence()?.firstOrNull())
        return code == 0
    }

    fun forceStopApp(packageName: String, trace: DecisionTrace? = null, isCancelled: () -> Boolean = { false }): Boolean =
        packageCommand("am force-stop $userArg $packageName", packageName, trace, isCancelled)

    /** Query once per batch as the same root identity and Android user that will perform the write. */
    fun installedEnabledStates(trace: DecisionTrace? = null, isCancelled: () -> Boolean = { false }): Map<String, Boolean>? {
        val user = HPackages.myUserId
        val (code, output) = execSU("pm list packages --user $user && echo HAIL_DISABLED && pm list packages -d --user $user", isCancelled)
        trace?.event("root_inventory", null, "user" to user, "exitCode" to code)
        if (code != 0 || output == null) return null
        val sections = output.lineSequence().map(String::trim).toList()
        val separator = sections.indexOf("HAIL_DISABLED")
        if (separator < 0) return null
        return buildMap {
            sections.forEachIndexed { index, line ->
                if (line.startsWith("package:")) put(line.removePrefix("package:"), index < separator)
            }
        }
    }

    fun setAppDisabled(packageName: String, disabled: Boolean, trace: DecisionTrace? = null): Boolean {
        val pkg = "'" + packageName.replace("'", "'\\''") + "'"
        val user = HPackages.myUserId
        val change = if (disabled) "disable" else "enable"
        val filter = if (disabled) "-d" else "-e"
        trace?.event("android_call", packageName, "method" to "root pm $change", "user" to user)
        val (code, output) = execSU("pm $change --user $user $pkg && pm list packages $filter --user $user $pkg")
        if (code != 0) throw IllegalStateException(output?.trim()?.takeIf { it.isNotEmpty() } ?: "pm ($code)")
        val lines = output.orEmpty().lineSequence().map(String::trim).toList()
        val observed = HPackages.currentEnabledSetting(packageName)
        val target = if (disabled) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val exact = if (observed != null) observed == target else {
            val state = if (disabled) "disabled" else "enabled"
            "Package $packageName new state: $state" in lines
        }
        val verified = exact && "package:$packageName" in lines
        trace?.event("readback", packageName, "reader" to "root pm list packages $filter", "exitCode" to code,
            "settingReader" to "local PackageManager", "observedSetting" to observed, "verified" to verified)
        return verified
    }

    /** One bounded root process per chunk, with independently verified per-package results. */
    fun setAppsFrozen(packages: List<String>, frozen: Boolean, mode: String, trace: DecisionTrace?,
                      onFailure: (String, Exception) -> Unit, isCancelled: () -> Boolean = { false }): Set<String> {
        // The permit check adds bytes per command; 32 worst-case package names fit
        // the command runner's argument budget with the app-private token path.
        if (packages.size > 32) return packages.chunked(32).flatMapTo(linkedSetOf()) {
            setAppsFrozen(it, frozen, mode, trace, onFailure, isCancelled)
        }
        val action = when (mode) {
            HailData.MODE_SU_DISABLE -> if (frozen) "disable" else "enable"
            HailData.MODE_SU_HIDE -> if (frozen) "hide" else "unhide"
            HailData.MODE_SU_SUSPEND -> if (frozen) "suspend" else "unsuspend"
            HailData.MODE_SU_STOP -> if (frozen) "force-stop" else return emptySet()
            else -> return emptySet()
        }
        val disable = mode == HailData.MODE_SU_DISABLE
        val permit = try { File.createTempFile("hail-root-batch-", ".active", app.cacheDir) }
        catch (error: Exception) { packages.forEach { onFailure(it, error) }; return emptySet() }
        val (batch, result) = try {
            val request = RootPackageBatch.create(packages, HPackages.myUserId, action,
                if (disable) if (frozen) "-d" else "-e" else null, permit.absolutePath)
            request to BoundedCommandRunner().execute(listOf("su", "-c", request.script),
                CommandLimits.MAX_TIMEOUT_MS, AtomicBoolean(false), isCancelled)
        } catch (error: Exception) {
            packages.forEach { onFailure(it, error) }
            return emptySet()
        } finally {
            // Killing su need not kill its privileged child. The shell also checks this
            // permit before each target, so cancellation cannot continue through the chunk.
            permit.delete()
        }
        if (result.exitCode == 130 && isCancelled()) throw CancellationException("Root package batch cancelled")
        val parsed = batch.parse(result.output)
        trace?.event("root_batch", null, "size" to packages.size, "action" to action,
            "complete" to parsed.complete, "exitCode" to result.exitCode, "timedOut" to result.timedOut)
        val verified = linkedSetOf<String>()
        packages.forEachIndexed { index, pkg ->
            try {
                val receipt = parsed.receipts[index]
                check(parsed.complete && receipt != null && receipt.exitCode == 0 &&
                    !result.truncated && !result.timedOut && result.exitCode == 0) {
                    receipt?.output?.take(350)?.takeIf(String::isNotBlank)
                        ?: "Root batch result is incomplete for $pkg; inspect state before retrying"
                }
                // Disable already verifies the exact override and root inventory below;
                // its fresh stopped-flag readback is performed by PackageLookup afterwards.
                val info = if (disable) null else HPackages.getApplicationInfoOrNull(pkg)
                val observedSetting = if (disable) HPackages.currentEnabledSetting(pkg) else null
                val expected = if (frozen) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                val reached = when (mode) {
                    HailData.MODE_SU_DISABLE -> pkg in parsed.inventory.orEmpty() &&
                        (if (observedSetting != null) observedSetting == expected else
                            "Package $pkg new state: ${if (frozen) "disabled" else "enabled"}" in receipt.output.lineSequence().map(String::trim))
                    HailData.MODE_SU_HIDE -> info != null && HPackages.isHidden(info) == frozen
                    HailData.MODE_SU_SUSPEND -> info != null && HTarget.N &&
                        (info.flags and ApplicationInfo.FLAG_SUSPENDED != 0) == frozen
                    HailData.MODE_SU_STOP -> info != null && info.flags and ApplicationInfo.FLAG_STOPPED != 0
                    else -> false
                }
                trace?.event("readback", pkg, "reader" to "root batch and PackageManager", "observedSetting" to observedSetting,
                    "verified" to reached)
                check(reached) { "Root package state could not be verified for $pkg" }
                verified += pkg
            } catch (error: Exception) {
                onFailure(pkg, error)
            }
        }
        return verified
    }

    fun setAppHidden(packageName: String, hidden: Boolean, trace: DecisionTrace? = null): Boolean =
        packageCommand("pm ${if (hidden) "hide" else "unhide"} $userArg $packageName", packageName, trace)

    fun setAppSuspended(packageName: String, suspended: Boolean, trace: DecisionTrace? = null): Boolean =
        packageCommand("pm ${if (suspended) "suspend" else "unsuspend"} $userArg $packageName", packageName, trace)

    fun uninstallApp(packageName: String) = execSU(
        "pm ${if (HPackages.canUninstallNormally(packageName)) "uninstall" else "uninstall $userArg"} $packageName"
    ).first == 0

    fun reinstallApp(packageName: String) = execSU("pm install-existing $userArg $packageName").first == 0

    @RequiresApi(Build.VERSION_CODES.P)
    fun setAppRestricted(packageName: String, restricted: Boolean) = execSU(
        "appops set $userArg $packageName RUN_ANY_IN_BACKGROUND ${if (restricted) "ignore" else "allow"}"
    ).first == 0

    fun grantPermission(packageName: String, permission: String) =
        execSU("pm grant $userArg $packageName $permission").first == 0
}
