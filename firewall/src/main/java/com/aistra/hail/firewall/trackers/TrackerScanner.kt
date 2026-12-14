package com.aistra.hail.firewall.trackers

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.util.AtomicFile
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.CrossUserAppInfo
import com.aistra.hail.firewall.utils.MultiUserApps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

object TrackerScanner {
    sealed class ScanResult {
        data class Success(
            val trackers: List<Tracker>,
            val complete: Boolean = true,
            val scannedAt: Long = 0,
            val addedIds: Set<Int> = emptySet(),
            val removedIds: Set<Int> = emptySet(),
            val evidence: Map<Int, List<String>> = emptyMap(),
            val inspection: PackageInspection? = null,
            val versionCode: Long = 0,
            val databaseStamp: String = "",
            val installationStamp: String = "",
        ) : ScanResult()
        object Failed : ScanResult()
    }

    internal const val MAX_APKS = 256
    private const val MAX_DEX_BYTES = 32 * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 256L * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 100_000
    private const val MAX_DEX_FILES = 128
    private val dexName = Regex("classes(?:[2-9][0-9]*|1[0-9]+)?\\.dex")

    /** Memory only: disk/fingerprint validation is always scheduled by the repository off the UI thread. */
    fun cachedResult(context: Context, packageName: String, userId: Int = 0): ScanResult? =
        TrackerRepository.cached(context, packageName, userId)

    suspend fun scan(context: Context, packageName: String, userId: Int = 0): ScanResult =
        TrackerRepository.scan(context, packageName, userId)

    private data class PackageSnapshot(
        val info: PackageInfo, val app: ApplicationInfo, val apks: List<String>,
        val inventoryComplete: Boolean, val grantsKnown: Boolean, val uid: Int?,
    )
    private data class ApkInventory(
        val fingerprint: ApkFingerprint, val dex: List<String>, val manifest: Boolean,
        val available: Boolean, val complete: Boolean,
    )

    /** Revalidates an installed identity before an automation decision; no DEX or manifest parsing. */
    internal suspend fun installationStamp(context: Context, packageName: String, userId: Int): String? =
        withContext(Dispatchers.IO) {
            try {
                val snapshot = packageSnapshot(context, packageName, userId) ?: return@withContext null
                if (!snapshot.inventoryComplete || snapshot.apks.isEmpty()) return@withContext null
                val coroutine = currentCoroutineContext()
                val apks = snapshot.apks.map { inventory(it) { coroutine.ensureActive() } }
                if (apks.any { !it.complete || !it.fingerprint.readable || !it.manifest }) return@withContext null
                val latest = packageSnapshot(context, packageName, userId) ?: return@withContext null
                if (latest.apks != snapshot.apks || latest.uid != snapshot.uid ||
                    versionCode(latest.info) != versionCode(snapshot.info) ||
                    latest.info.firstInstallTime != snapshot.info.firstInstallTime ||
                    latest.info.lastUpdateTime != snapshot.info.lastUpdateTime
                ) return@withContext null
                ScanFingerprint(packageName, userId, versionCode(snapshot.info), snapshot.info.firstInstallTime,
                    snapshot.info.lastUpdateTime, "", apks.map { it.fingerprint }, snapshot.uid).installationStamp()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { null }
        }

    /** This is the only scanning implementation. Repository requests, both tabs and workers share it. */
    internal suspend fun performScan(
        context: Context, packageName: String, userId: Int, bypassCache: Boolean = false,
        persistIfCurrent: (() -> Unit) -> Unit,
    ): ScanResult {
        val coroutine = currentCoroutineContext()
        val checkCancelled = { coroutine.ensureActive(); Unit }
        return try {
            val catalog = TrackerRegistry.snapshot(context)
            val definitions = catalog.trackers
            val database = catalog.stamp
            val index = catalog.index
            val snapshot = packageSnapshot(context, packageName, userId) ?: return ScanResult.Failed
            val inventories = snapshot.apks.take(MAX_APKS).map { path -> inventory(path, checkCancelled) }
            if (inventories.isEmpty()) return ScanResult.Failed
            val fingerprint = ScanFingerprint(packageName, userId, versionCode(snapshot.info),
                snapshot.info.firstInstallTime, snapshot.info.lastUpdateTime, database, inventories.map { it.fingerprint }, snapshot.uid)
            val store = CacheStore(context, packageName, userId)
            store.read("current", definitions)?.takeIf {
                !bypassCache && it.fingerprint.reusableFor(fingerprint) &&
                    (it.result.complete || System.currentTimeMillis() - it.result.scannedAt in 0..300_000L)
            }?.let {
                // Permission grants/component overrides can change without an APK update.
                return it.result.copy(inspection = refreshRuntimeInspection(it.result.inspection, snapshot))
            }
            val evidence = linkedMapOf<Int, MutableSet<String>>()
            val manifestComponents = linkedMapOf<Pair<String, String>, InspectedComponent>()
            val manifestPermissions = linkedSetOf<String>()
            var complete = snapshot.inventoryComplete && inventories.all { it.complete }
            var manifestComplete = complete
            var inspectedFiles = 0
            var totalBytes = 0L
            var dexFiles = 0
            for (apk in inventories) {
                checkCancelled()
                if (!apk.available) { complete = false; manifestComplete = false; continue }
                try {
                    ZipFile(apk.fingerprint.path).use { zip ->
                        val manifest = zip.getEntry("AndroidManifest.xml")
                        if (manifest == null || !apk.manifest || manifest.size > MAX_MANIFEST_BYTES ||
                            totalBytes + manifest.size.coerceAtLeast(0) > MAX_TOTAL_BYTES
                        ) { complete = false; manifestComplete = false } else {
                            val bytes = zip.getInputStream(manifest).use { it.readBytesBounded(MAX_MANIFEST_BYTES, checkCancelled) }
                            if (bytes == null) { complete = false; manifestComplete = false } else {
                                totalBytes += bytes.size
                                val parsed = ManifestTrackerReader.scan(bytes, packageName, snapshot.app.targetSdkVersion)
                                complete = complete && parsed.complete
                                manifestComplete = manifestComplete && parsed.complete
                                if (parsed.complete) inspectedFiles++
                                parsed.components.forEach {
                                    manifestComponents[it.type to it.name] = it
                                    index.matchComponent(it.name, evidence)
                                }
                                manifestPermissions.addAll(parsed.permissions)
                            }
                        }
                        for (name in apk.dex) {
                            checkCancelled()
                            dexFiles++
                            val entry = zip.getEntry(name)
                            if (entry == null || dexFiles > MAX_DEX_FILES || entry.size > MAX_DEX_BYTES ||
                                totalBytes + entry.size.coerceAtLeast(0) > MAX_TOTAL_BYTES
                            ) { complete = false; continue }
                            val remaining = minOf(MAX_DEX_BYTES.toLong(), MAX_TOTAL_BYTES - totalBytes).toInt()
                            val read = zip.getInputStream(entry).use { input ->
                                input.withBoundedDexBuffer(context.cacheDir, remaining, checkCancelled) { buffer ->
                                    totalBytes += buffer.limit()
                                    DexTrackerReader.scan(buffer, index, evidence, checkCancelled)
                                }
                            }
                            if (read == null) { complete = false; continue }
                            complete = complete && read.complete
                            if (read.complete || read.classesRead > 0) inspectedFiles++
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (_: Exception) { complete = false; manifestComplete = false }
            }
            // Recheck inventory after reading, including content CRCs, to catch replacement during a scan.
            val latest = packageSnapshot(context, packageName, userId) ?: return ScanResult.Failed
            val after = latest.apks.take(MAX_APKS).map { inventory(it, checkCancelled).fingerprint }
            val afterFingerprint = ScanFingerprint(packageName, userId, versionCode(latest.info),
                latest.info.firstInstallTime, latest.info.lastUpdateTime, database, after, latest.uid)
            if (afterFingerprint != fingerprint) throw TrackerScanSupersededException()
            if (inspectedFiles == 0 && evidence.isEmpty()) return ScanResult.Failed
            if (snapshot.app.flags and ApplicationInfo.FLAG_HAS_CODE != 0 && dexFiles == 0) complete = false
            val pmInspection = inspectPackage(snapshot)
            val components = manifestComponents.toMutableMap()
            pmInspection.components.forEach { pm ->
                val declared = components[pm.type to pm.name]
                components[pm.type to pm.name] = pm.copy(bootReceiver = declared?.bootReceiver == true)
                index.matchComponent(pm.name, evidence)
            }
            val grants = pmInspection.permissions.associate { it.name to it.granted }
            val inspection = pmInspection.copy(
                components = components.values.sortedWith(compareBy({ it.type }, { it.name })),
                permissions = (manifestPermissions + grants.keys).sorted().map { InspectedPermission(it, grants[it]) },
                complete = manifestComplete,
            )
            val found = evidence.keys
            val previous = store.read("history", definitions)
            val changes = TrackerHistory.changes(previous?.fingerprint,
                previous?.result?.trackers?.map { it.id }?.toSet().orEmpty(), fingerprint, found, complete,
                TrackerChange(previous?.result?.addedIds.orEmpty(), previous?.result?.removedIds.orEmpty()))
            val result = ScanResult.Success(definitions.filter { it.id in found }.sortedBy { it.name.lowercase(Locale.ROOT) },
                complete, System.currentTimeMillis(), changes.added, changes.removed,
                evidence.mapValues { it.value.toList() }, inspection, fingerprint.versionCode, database, fingerprint.installationStamp())
            persistIfCurrent {
                val stored = StoredTrackerScan(fingerprint, result)
                store.write("current", stored)
                if (complete) store.write("history", stored)
            }
            result
        } catch (superseded: TrackerScanSupersededException) { throw superseded
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { ScanResult.Failed }
    }

    @Suppress("DEPRECATION")
    private fun packageSnapshot(context: Context, name: String, userId: Int): PackageSnapshot? {
        if (userId < 0 || name.isBlank()) return null
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES or
            PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS or PackageManager.GET_DISABLED_COMPONENTS
        val pm = context.packageManager
        if (userId == Process.myUid() / 100_000) {
            val info = pm.getPackageInfo(name, flags)
            val app = info.applicationInfo ?: return null
            if (app.uid < 0 || app.uid / 100_000 != userId) return null
            val paths = listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()
            return PackageSnapshot(info, app, paths.distinct().sorted(), paths.size <= MAX_APKS, true, app.uid)
        }
        // CrossUserAppInfo has a primary-user fallback for labels. Reject it for security-sensitive identities.
        val accessible = CrossUserAppInfo.applicationInfo(context, name, userId)?.takeIf {
            it.uid >= 0 && it.uid / 100_000 == userId
        }
        val known = if (accessible == null) MultiUserApps.cachedSnapshot(context).apps.firstOrNull {
            it.userId == userId && it.packageName == name && it.uid / 100_000 == userId
        } else null
        val path = accessible?.sourceDir ?: known?.apkPath ?: return null
        val source = File(path).let { if (it.isDirectory) File(it, "base.apk") else it }
        val info = pm.getPackageArchiveInfo(source.path, flags)?.takeIf { it.packageName == name } ?: return null
        val app = accessible ?: info.applicationInfo ?: return null
        val siblings = source.parentFile?.listFiles { file -> file.isFile && file.extension == "apk" }
        val paths = if (accessible != null) (listOf(source.path) + accessible.splitSourceDirs.orEmpty()).distinct()
            else siblings?.map { it.path }?.sorted() ?: listOf(source.path)
        // A cached shell inventory cannot establish that a locked/inaccessible profile is still installed.
        return PackageSnapshot(info, app, paths.sorted(), paths.size <= MAX_APKS && accessible != null,
            false, accessible?.uid ?: known?.uid)
    }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    private fun inventory(path: String, checkCancelled: () -> Unit): ApkInventory {
        val file = File(path)
        val dex = mutableListOf<String>()
        var hasManifest = false
        var readable = true
        var available = false
        var complete = true
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            ZipFile(file).use { zip ->
                available = true
                val entries = zip.entries()
                var count = 0
                val seen = hashSetOf<String>()
                while (entries.hasMoreElements()) {
                    checkCancelled()
                    if (++count > MAX_ZIP_ENTRIES) { readable = false; complete = false; break }
                    val entry = entries.nextElement()
                    digest.update("${entry.name}\u0000${entry.crc}:${entry.size}:${entry.compressedSize}\n".toByteArray(Charsets.UTF_8))
                    val isDex = dexName.matches(entry.name)
                    if (isDex || entry.name == "AndroidManifest.xml") {
                        if (!seen.add(entry.name) || entry.size < 0 || entry.crc < 0) { readable = false; complete = false }
                    }
                    if (isDex) {
                        if (dex.size < MAX_DEX_FILES) dex.add(entry.name) else complete = false
                    }
                    if (entry.name.endsWith(".dex") && !isDex) complete = false
                    if (entry.name == "AndroidManifest.xml") hasManifest = true
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { readable = false; complete = false }
        val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return ApkInventory(ApkFingerprint(file.absolutePath, file.length(), file.lastModified(), hash, readable), dex, hasManifest,
            available, complete)
    }

    private fun inspectPackage(snapshot: PackageSnapshot): PackageInspection {
        val info = snapshot.info
        val components = buildList {
            info.activities?.forEach { add(InspectedComponent(it.name, "activity", it.exported, it.enabled && snapshot.app.enabled, it.permission)) }
            info.services?.forEach { add(InspectedComponent(it.name, "service", it.exported, it.enabled && snapshot.app.enabled, it.permission)) }
            info.receivers?.forEach { add(InspectedComponent(it.name, "receiver", it.exported, it.enabled && snapshot.app.enabled, it.permission)) }
            info.providers?.forEach { add(InspectedComponent(it.name, "provider", it.exported, it.enabled && snapshot.app.enabled,
                listOfNotNull(it.readPermission, it.writePermission).distinct().joinToString(", ").ifEmpty { null })) }
        }
        val permissions = info.requestedPermissions.orEmpty().mapIndexed { i, permission ->
            val granted = if (!snapshot.grantsKnown) null else info.requestedPermissionsFlags?.getOrNull(i)?.let {
                it and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
            }
            InspectedPermission(permission, granted)
        }
        @Suppress("DEPRECATION")
        return PackageInspection(components, permissions, false, info.sharedUserId, snapshot.uid)
    }

    private fun refreshRuntimeInspection(cached: PackageInspection?, snapshot: PackageSnapshot): PackageInspection {
        val runtime = inspectPackage(snapshot)
        if (cached == null) return runtime
        val components = cached.components.associateByTo(linkedMapOf()) { it.type to it.name }
        runtime.components.forEach { component ->
            components[component.type to component.name] = component.copy(
                bootReceiver = components[component.type to component.name]?.bootReceiver == true)
        }
        val grants = runtime.permissions.associate { it.name to it.granted }
        return cached.copy(components = components.values.toList(), permissions = cached.permissions.map {
            it.copy(granted = grants[it.name])
        }, sharedUserId = runtime.sharedUserId, uid = runtime.uid)
    }

    internal fun invalidateDisk(context: Context, name: String, userId: Int, forget: Boolean = false) {
        CacheStore(context, name, userId).delete("current")
        if (forget) CacheStore(context, name, userId).delete("history")
    }

    private class CacheStore(context: Context, name: String, userId: Int) {
        private val directory = File(context.filesDir, "tracker_scans")
        private val key = TrackerRegistry.sha256(AppKey.of(userId, name).toByteArray(Charsets.UTF_8))
        private fun file(suffix: String) = AtomicFile(File(directory, "$key.$suffix.json"))
        fun read(suffix: String, definitions: List<Tracker>): StoredTrackerScan? = try {
            file(suffix).openRead().use { input ->
                StoredTrackerScan.decode(input.readBytesBounded(2_000_000)?.toString(Charsets.UTF_8), definitions)
            }
        } catch (_: Exception) { null }
        fun write(suffix: String, scan: StoredTrackerScan) {
            try {
                val bytes = scan.encode().toByteArray(Charsets.UTF_8)
                if (bytes.size > 2_000_000) return
                directory.mkdirs()
                val atomic = file(suffix)
                val output = atomic.startWrite()
                try { output.write(bytes); atomic.finishWrite(output) } catch (_: Exception) { atomic.failWrite(output) }
            } catch (_: Exception) { /* A cache write failure must not discard a valid inspection. */ }
        }
        fun delete(suffix: String) { file(suffix).delete() }
    }
}
