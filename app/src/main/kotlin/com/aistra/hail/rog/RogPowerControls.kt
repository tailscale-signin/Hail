package com.aistra.hail.rog

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.aistra.hail.charging.AsusGlobalModeProfile
import com.aistra.hail.utils.HPackages
import com.aistra.hail.rog.power.ManagedApp
import com.aistra.hail.utils.ShizukuCommandClient
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class RogNativeMode(val id: Int, val game: Int, val label: String) {
    DYNAMIC(9, 0, "Dynamic"), X_MODE(5, 1, "X Mode"), ULTRA_DURABLE(11, 0, "Ultra Durable")
}

internal object RogNativeModeProfile {
    const val TILE = "com.asus.gamecenter/.tile.XModeTileService"
    private const val FULL_TILE = "com.asus.gamecenter/com.asus.gamecenter.tile.XModeTileService"
    fun decode(global: Int?, system: Int?, game: Int?): RogNativeMode? =
        RogNativeMode.entries.firstOrNull { it.id == global && it.id == system && it.game == game }
    fun decodeSnapshot(values: Map<String, String>): RogNativeMode? = decode(
        values["global:asus_sys_mode"]?.toIntOrNull(),
        values["system:asus_power_saver_mode"]?.toIntOrNull(),
        values["global:asus_gamemode"]?.toIntOrNull())

    /** Missing, duplicated or failed settings reads cannot confirm a mode. */
    fun parseReadback(output: String): Map<String, String> {
        val fields = output.lineSequence().map { it.split('=', limit = 2) }
            .filter { it.size == 2 && it[0] in setOf("global", "system", "game", "charging", "tiles") }
            .groupBy { it[0] }
        return fields.mapNotNull { (key, rows) ->
            rows.singleOrNull()?.let { key to it[1].trim() }
        }.toMap()
    }

    fun configured(tiles: String): Boolean =
        tiles.split(',').map { it.trim() }.any { it == "custom($TILE)" || it == "custom($FULL_TILE)" }
    fun mayToggle(mode: RogNativeMode?, enable: Boolean): Boolean =
        if (enable) mode == RogNativeMode.DYNAMIC || mode == RogNativeMode.ULTRA_DURABLE
        else mode == RogNativeMode.X_MODE
    fun confirmed(mode: RogNativeMode?, enable: Boolean): Boolean =
        mode != null && (mode == RogNativeMode.X_MODE) == enable
}

/** Android controls are distinct from unqualified ASUS proprietary modes. */
internal object RogPowerControls {
    private const val OP = "RUN_ANY_IN_BACKGROUND"
    private val lock = Mutex()
    private var cached: Set<String>? = null
    private var sampledAt = -1L
    private var sampledGeneration = -1L
    private var sampledUid: Int? = null
    val available get() = RogDevice.isAsus && Build.VERSION.SDK_INT >= 28 &&
        HPackages.myUserId == 0 && ShizukuConnection.state.value.let { it.ready && it.uid in listOf(0, 2000) }

    internal fun packageName(value: String): Boolean =
        value.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))

    internal fun parseRestricted(output: String): Set<String>? {
        val lines = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty() || lines == listOf("No operations.")) return emptySet()
        // Android's own package has a single-part name.
        return if (lines.all { it == "android" || packageName(it) }) lines.toSet() else null
    }

    internal fun parseMode(output: String): String? {
        // For an app without its own record, Android adds the operation's default on a second line.
        // Rejecting that left every newly marked app unrestricted and retried it endlessly.
        val lines = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.firstOrNull() == "No operations." && lines.size <= 2 &&
            lines.drop(1).all { it.matches(Regex("Default mode: [a-z]+")) }) return "default"
        if (output.lineSequence().any { it.contains("error", true) || it.contains("exception", true) || it.contains("permission denied", true) }) return null
        val modes = output.lineSequence().mapNotNull {
            Regex("^\\s*(?:Uid mode: )?RUN_ANY_IN_BACKGROUND: (allow|ignore|deny|default|foreground)(?:;.*)?$")
                .matchEntire(it)?.groupValues?.get(1)
        }.distinct().toList()
        return modes.singleOrNull()
    }

    internal suspend fun command(vararg args: String): String = execute(args.toList(), 5_000)

    /** Batch related reads and writes: each Shizuku command starts and stops its own process. */
    internal suspend fun shell(script: String, timeoutMs: Long = 5_000): String =
        execute(listOf("/system/bin/sh", "-c", script), timeoutMs)

    /** The focused task in the same form as the firewall helper's reply, without using that helper. */
    internal suspend fun foregroundTask(): String =
        execute(listOf(com.aistra.hail.shizuku.HailCommandService.FOREGROUND_TASK), 3_000)

    private suspend fun execute(args: List<String>, timeoutMs: Long): String {
        check(available) { "Authorized ASUS owner-user Shizuku required" }
        val identity = ShizukuConnection.state.value
        val result = ShizukuCommandClient.execute(args, timeoutMs)
        val current = ShizukuConnection.state.value
        check(available && current.generation == identity.generation && current.uid == identity.uid) {
            "Shizuku session changed; check native settings"
        }
        check(result.exitCode == 0 && !result.timedOut && !result.truncated) {
            "Power control unavailable: " + result.output.take(180)
        }
        return result.output.trim()
    }

    /** Single bounded query, not one privileged process per visible app. Unknown never means enabled. */
    suspend fun restrictedApps(force: Boolean = false): Set<String>? = lock.withLock {
        if (!available) { cached = null; sampledAt = -1; return@withLock null }
        val session = ShizukuConnection.state.value
        val generation = session.generation
        val now = SystemClock.elapsedRealtime()
        if (!force && generation == sampledGeneration && session.uid == sampledUid && sampledAt >= 0 && now - sampledAt < 15_000)
            return@withLock cached
        cached = try {
            parseRestricted(command("/system/bin/cmd", "appops", "query-op", "--user", "0", OP, "ignore"))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        sampledGeneration = generation
        sampledUid = session.uid
        sampledAt = now
        cached
    }

    fun eligible(context: Context, info: ApplicationInfo): Boolean =
        RogDevice.isAsus && HPackages.myUserId == 0 && Build.VERSION.SDK_INT >= 28 &&
            packageName(info.packageName) && info.packageName != context.packageName &&
            info.flags and ApplicationInfo.FLAG_SYSTEM == 0 &&
            context.packageManager.getPackagesForUid(info.uid)?.toSet() == setOf(info.packageName)

    suspend fun restrictionMode(pkg: String): String? = lock.withLock {
        check(packageName(pkg))
        parseMode(command("/system/bin/cmd", "appops", "get", "--user", "0", pkg, OP))
    }

    fun hasRestrictionRecord(context: Context, pkg: String, uid: Int, installed: Long): Boolean =
        context.getSharedPreferences("rog_app_power", Context.MODE_PRIVATE).contains("prior:$uid:$installed:$pkg")

    @Suppress("DEPRECATION")
    suspend fun setAppRestriction(context: Context, app: ManagedApp, restricted: Boolean,
                                  current: () -> Boolean): String = lock.withLock {
        val pkg = app.pkg
        check(packageName(pkg))
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        check(eligible(context, info)) { "System, shared-UID or Hail apps must use native settings" }
        val prefs = context.getSharedPreferences("rog_app_power", Context.MODE_PRIVATE)
        @Suppress("DEPRECATION")
        val installed = context.packageManager.getPackageInfo(pkg, 0).firstInstallTime
        check(info.uid == app.uid && installed == app.installed && current()) { "Power policy changed" }
        val key = "prior:${info.uid}:$installed:$pkg"
        val before = requireNotNull(parseMode(command("/system/bin/cmd", "appops", "get", "--user", "0", pkg, OP))) {
            "Cannot establish existing Android background restriction"
        }
        check(current() && context.packageManager.getPackageInfo(pkg, 0).let {
            it.applicationInfo?.uid == app.uid && it.firstInstallTime == installed
        }) { "Power policy or installation changed" }
        if (restricted && before == "ignore") return@withLock "Android background restriction already active"
        if (!restricted && before != "ignore") {
            // Preserve a policy changed outside Hail and retire our stale ownership record.
            if (prefs.contains(key)) check(prefs.edit().remove(key).commit())
            return@withLock "Android background policy already changed; external state preserved"
        }
        check(!restricted || before in setOf("allow", "default")) { "Existing policy is not safe to replace; use native settings" }
        if (!restricted) check(prefs.contains(key)) {
            "This restriction was set outside Hail; use native battery settings to change it"
        }
        val target = if (restricted) "ignore" else prefs.getString(key, "default").takeIf { it in setOf("allow", "default") } ?: "default"
        if (restricted) check(prefs.edit().putString(key, before).commit()) { "Cannot save original app policy" }
        sampledAt = -1
        cached = null
        command("/system/bin/cmd", "appops", "set", "--user", "0", pkg, OP, target)
        val after = parseMode(command("/system/bin/cmd", "appops", "get", "--user", "0", pkg, OP))
        check(after == target || target == "default" && after == "allow") {
            "Android policy not verified; inspect native app battery settings before retrying"
        }
        if (!restricted) check(prefs.edit().remove(key).commit())
        if (restricted) "Android background battery restriction verified" else "Android background restriction removed"
    }

    /** Android ignores Battery Saver requests on any charger, including a wireless one. */
    fun onExternalPower(context: Context): Boolean =
        (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    suspend fun setAndroidSaver(context: Context, enabled: Boolean): String = lock.withLock {
        check(!enabled || !onExternalPower(context)) {
            "Android keeps Battery Saver off while charging. Unplug the charger, then try again."
        }
        command("/system/bin/cmd", "power", "set-mode", if (enabled) "1" else "0")
        // Android can acknowledge the request before the new state is visible to apps.
        repeat(8) {
            delay(500)
            if (context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == enabled)
                return@withLock "Android Battery Saver " + if (enabled) "on" else "off"
        }
        error("Android did not confirm Battery Saver; check the native battery settings")
    }

    data class NativeModeState(val mode: RogNativeMode?, val tileConfigured: Boolean, val chargingMode: String?,
        val evidence: String)
    val nativeProfileAvailable get() = available && AsusGlobalModeProfile.supports(RogDevice.fingerprint)

    private suspend fun readNativeMode(): NativeModeState {
        check(nativeProfileAvailable) { "ASUS mode profile is not qualified for this firmware" }
        val script = """
            set -e
            printf 'global='; settings --user 0 get global asus_sys_mode
            printf 'system='; settings --user 0 get system asus_power_saver_mode
            printf 'game='; settings --user 0 get global asus_gamemode
            printf 'charging='; settings --user 0 get global asus_sys_charging_mode
            printf 'tiles='; settings --user 0 get secure sysui_qs_tiles
        """.trimIndent()
        val values = RogNativeModeProfile.parseReadback(command("/system/bin/sh", "-c", script))
        val mode = RogNativeModeProfile.decode(values["global"]?.toIntOrNull(),
            values["system"]?.toIntOrNull(), values["game"]?.toIntOrNull())
        val tile = RogNativeModeProfile.configured(values["tiles"].orEmpty())
        return NativeModeState(mode, tile, values["charging"]?.takeIf { it == "0" || it == "1" },
            "System mode=${values["global"] ?: "?"}; power saver mode=${values["system"] ?: "?"}; game mode=${values["game"] ?: "?"}; X Mode tile configured=$tile")
    }

    suspend fun nativeModeState(): NativeModeState = lock.withLock { readNativeMode() }

    /** One explicit user request, one native tile click, bounded readback; never replay a toggle. */
    suspend fun requestXMode(enable: Boolean): String = lock.withLock {
        val session = ShizukuConnection.state.value
        fun checkSession() {
            val now = ShizukuConnection.state.value
            check(nativeProfileAvailable && now.generation == session.generation && now.uid == session.uid) {
                "Shizuku session changed; check ASUS native mode"
            }
        }
        if (enable) com.aistra.hail.rog.power.AsusPowerProtection.ensureEnabled(com.aistra.hail.HailApp.app)
        val before = readNativeMode()
        checkSession()
        if (RogNativeModeProfile.confirmed(before.mode, enable))
            return@withLock "Already in ${before.mode?.label}"
        check(RogNativeModeProfile.mayToggle(before.mode, enable)) {
            "Native mode unknown or inconsistent; use ASUS settings instead"
        }
        check(before.tileConfigured && before.chargingMode != null) {
            "Native X Mode tile or charging mode is not readable; use ASUS settings"
        }
        // A configured component is evidence, not proof the OEM accepts a shell click.
        checkSession()
        command("/system/bin/cmd", "statusbar", "click-tile", RogNativeModeProfile.TILE)
        var previousConfirmed: RogNativeMode? = null
        repeat(5) {
            delay(1000L)
            checkSession()
            val after = readNativeMode()
            checkSession()
            check(after.chargingMode == before.chargingMode) {
                "Native charging selector changed or became unreadable; inspect ASUS battery settings. No automatic retry."
            }
            val confirmed = after.mode?.takeIf { RogNativeModeProfile.confirmed(it, enable) }
            if (confirmed != null && previousConfirmed == confirmed)
                return@withLock "ASUS mode readback: ${confirmed.label} (two consistent samples). Hardware performance not independently verified."
            previousConfirmed = confirmed
        }
        error("ASUS did not confirm the requested X Mode transition. Check native settings; no automatic retry.")
    }

    /** Observe the selected app only; never collect the full usage history or unrelated settings. */
    suspend fun appPowerEvidence(pkg: String): String = lock.withLock {
        check(packageName(pkg)) { "Invalid package" }
        suspend fun read(vararg args: String): String = try { command(*args).take(800) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { "Unavailable: " + (error.message ?: "unknown") }
        val background = read("/system/bin/cmd", "appops", "get", "--user", "0", pkg, OP)
        val runBackground = read("/system/bin/cmd", "appops", "get", "--user", "0", pkg, "RUN_IN_BACKGROUND")
        val bucket = read("/system/bin/am", "get-standby-bucket", "--user", "0", pkg)
        "App: $pkg\nFirmware: ${Build.FINGERPRINT}\nRUN_ANY_IN_BACKGROUND: $background\nRUN_IN_BACKGROUND: $runBackground\nStandby bucket: $bucket\nAndroid evidence only; ASUS proprietary app policy is not inferred."
    }

    data class NativeModeScreen(val component: ComponentName, val name: String)

    /** Discover only exported, enabled ASUS activities the app is allowed to launch. */
    @Suppress("DEPRECATION")
    fun nativeModeScreens(context: Context): List<NativeModeScreen> {
        if (!RogDevice.isAsus) return emptyList()
        val pm = context.packageManager
        val packages = listOf("com.asus.gamecenter", "com.asus.armourycrate", "com.asus.settings")
        val modeName = Regex("system.?mode|power.?mode|battery.?mode|console", RegexOption.IGNORE_CASE)
        return packages.flatMap { pkg ->
            val info = try { pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES) }
            catch (_: PackageManager.NameNotFoundException) { null }
            info?.activities.orEmpty().filter { activity ->
                activity.exported && activity.enabled && activity.applicationInfo.enabled &&
                    modeName.containsMatchIn(activity.name) &&
                    (activity.permission == null || pm.checkPermission(activity.permission, context.packageName) == PackageManager.PERMISSION_GRANTED)
            }.map { NativeModeScreen(ComponentName(pkg, it.name), it.name.substringAfterLast('.')) }
        }.sortedBy { if (it.name.contains("mode", true)) 0 else 1 }
    }

    fun openNativeModes(context: Context): Boolean {
        val screens = nativeModeScreens(context)
        val intents = screens.map { Intent().setComponent(it.component) } +
            listOfNotNull(context.packageManager.getLaunchIntentForPackage("com.asus.gamecenter"),
                context.packageManager.getLaunchIntentForPackage("com.asus.armourycrate"),
                Intent(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS))
        return intents.any { intent ->
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: RuntimeException) { false }
        }
    }

    /** Read-only inventory of native quick settings mode tiles, not authorization to click them. */
    suspend fun nativeTileEvidence(): String = lock.withLock {
        val script = """
            printf 'Configured mode-related Quick Settings tiles:\n'
            settings --user 0 get secure sysui_qs_tiles 2>/dev/null | tr ',' '\n' |
                grep -Ei 'asus|rog|xmode|x_mode|durable|performance|battery|power|saver' | head -n 30
            printf '\nASUS / mode-related tile services:\n'
            cmd package query-services --user 0 --brief -a android.service.quicksettings.action.QS_TILE 2>/dev/null |
                grep -Ei 'asus|rog|xmode|x_mode|durable|performance|battery|power|saver' | head -n 40
            true
        """.trimIndent()
        command("/system/bin/sh", "-c", script)
    }

    /** Only small numeric/boolean settings with relevant OEM names. No mode writes. */
    suspend fun nativeModeSnapshot(): Map<String, String> = lock.withLock {
        val script = """
            for ns in system secure global; do
                settings --user 0 list "${'$'}ns" 2>/dev/null |
                    grep -Ei '^((asus|rog|power_master|powermaster)[^=]*(power|mode|battery|performance|durable|saver)[^=]*|x_?mode[^=]*|system_?mode[^=]*|performance_?mode[^=]*)=' |
                    head -n 50 |
                    while IFS= read -r line; do printf '%s:%s\n' "${'$'}ns" "${'$'}line"; done
            done
            true
        """.trimIndent()
        command("/system/bin/sh", "-c", script).lineSequence().mapNotNull {
            val parts = it.split('=', limit = 2)
            if (parts.size == 2 && parts[0].length <= 180 &&
                parts[1].matches(Regex("[-+]?[0-9]{1,10}|true|false|on|off", RegexOption.IGNORE_CASE)))
                parts[0] to parts[1] else null
        }.take(150).toMap()
    }
}
