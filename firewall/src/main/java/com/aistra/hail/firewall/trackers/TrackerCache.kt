package com.aistra.hail.firewall.trackers

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal data class ApkFingerprint(
    val path: String,
    val size: Long,
    val modified: Long,
    /** SHA-256 of the complete ZIP entry inventory, including each entry's content CRC and sizes. */
    val contentStamp: String,
    val readable: Boolean,
)

internal data class ScanFingerprint(
    val packageName: String,
    val userId: Int,
    val versionCode: Long,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
    val databaseStamp: String,
    val apks: List<ApkFingerprint>,
    val uid: Int? = null,
) {
    fun sameInstallation(other: ScanFingerprint): Boolean =
        packageName == other.packageName && userId == other.userId && uid == other.uid &&
            (firstInstallTime == 0L || other.firstInstallTime == 0L || firstInstallTime == other.firstInstallTime)

    fun sameApk(other: ScanFingerprint): Boolean = sameInstallation(other) && versionCode == other.versionCode &&
        firstInstallTime == other.firstInstallTime && lastUpdateTime == other.lastUpdateTime && apks == other.apks

    fun reusableFor(other: ScanFingerprint): Boolean = apks.isNotEmpty() && apks.all { it.readable } &&
        databaseStamp == other.databaseStamp && sameApk(other)

    fun installationStamp(): String = TrackerRegistry.sha256(buildString {
        append(packageName).append('\u0000').append(userId).append('\u0000').append(uid).append('\u0000')
        append(versionCode).append('\u0000').append(firstInstallTime).append('\u0000').append(lastUpdateTime)
        apks.forEach { append('\u0000').append(it.path).append('\u0000').append(it.size).append('\u0000')
            .append(it.modified).append('\u0000').append(it.contentStamp).append('\u0000').append(it.readable) }
    }.toByteArray(Charsets.UTF_8))

    fun toJson(): JSONObject = JSONObject().put("package", packageName).put("user", userId)
        .put("version", versionCode).put("installed", firstInstallTime).put("updated", lastUpdateTime)
        .put("database", databaseStamp).put("uid", uid).put("apks", JSONArray().also { array ->
            apks.forEach { array.put(JSONObject().put("path", it.path).put("size", it.size)
                .put("modified", it.modified).put("content", it.contentStamp).put("readable", it.readable)) }
        })

    companion object {
        fun fromJson(json: JSONObject): ScanFingerprint = ScanFingerprint(
            json.getString("package"), json.getInt("user"), json.getLong("version"), json.getLong("installed"),
            json.getLong("updated"), json.getString("database"), json.getJSONArray("apks").let { array ->
                require(array.length() <= TrackerScanner.MAX_APKS)
                List(array.length()) { i -> array.getJSONObject(i).let {
                    ApkFingerprint(it.getString("path"), it.getLong("size"), it.getLong("modified"),
                        it.getString("content"), it.getBoolean("readable"))
                } }
            }, if (json.isNull("uid")) null else json.getInt("uid"),
        )
    }
}

internal data class TrackerChange(val added: Set<Int> = emptySet(), val removed: Set<Int> = emptySet())

internal object TrackerHistory {
    /** An incomplete scan or new database cannot establish removals or changes caused by an app update. */
    fun changes(previous: ScanFingerprint?, previousIds: Set<Int>, current: ScanFingerprint,
        currentIds: Set<Int>, complete: Boolean, previousChange: TrackerChange = TrackerChange()): TrackerChange {
        if (!complete || previous == null || !previous.sameInstallation(current) ||
            previous.databaseStamp != current.databaseStamp
        ) return TrackerChange()
        if (previous.sameApk(current)) return previousChange
        return TrackerChange(currentIds - previousIds, previousIds - currentIds)
    }
}

internal data class StoredTrackerScan(val fingerprint: ScanFingerprint, val result: TrackerScanner.ScanResult.Success) {
    fun encode(): String = JSONObject().put("schema", SCHEMA).put("fingerprint", fingerprint.toJson())
        .put("complete", result.complete).put("scanned", result.scannedAt)
        .put("ids", JSONArray(result.trackers.map { it.id })).put("added", JSONArray(result.addedIds.toList()))
        .put("removed", JSONArray(result.removedIds.toList())).put("evidence", JSONObject().also { json ->
            result.evidence.forEach { (id, values) -> json.put(id.toString(), JSONArray(values)) }
        }).put("inspection", result.inspection?.let { inspection ->
            JSONObject().put("complete", inspection.complete).put("uid", inspection.uid)
                .put("shared", inspection.sharedUserId).put("components", JSONArray().also { array ->
                    inspection.components.forEach { component ->
                        array.put(JSONObject().put("name", component.name).put("type", component.type)
                            .put("exported", component.exported).put("enabled", component.enabled)
                            .put("permission", component.permission).put("boot", component.bootReceiver))
                    }
                }).put("permissions", JSONArray().also { array ->
                    inspection.permissions.forEach { array.put(JSONObject().put("name", it.name).put("granted", it.granted)) }
                })
        }).toString()

    companion object {
        private const val SCHEMA = 3
        fun decode(text: String?, definitions: List<Tracker>): StoredTrackerScan? = try {
            if (text == null || text.length > 2_000_000) null else {
                val json = JSONObject(text)
                require(json.getInt("schema") == SCHEMA)
                val fingerprint = ScanFingerprint.fromJson(json.getJSONObject("fingerprint"))
                val ids = ids(json.getJSONArray("ids"))
                val inspection = json.optJSONObject("inspection")?.let { data ->
                    val components = data.getJSONArray("components")
                    val permissions = data.getJSONArray("permissions")
                    require(components.length() <= 20_000 && permissions.length() <= 10_000)
                    PackageInspection(
                        List(components.length()) { i -> components.getJSONObject(i).let {
                            InspectedComponent(it.getString("name"), it.getString("type"), it.getBoolean("exported"),
                                it.getBoolean("enabled"), it.nullableString("permission"), it.getBoolean("boot"))
                        } },
                        List(permissions.length()) { i -> permissions.getJSONObject(i).let {
                            InspectedPermission(it.getString("name"), if (it.isNull("granted")) null else it.getBoolean("granted"))
                        } }, data.getBoolean("complete"), data.nullableString("shared"),
                        if (data.isNull("uid")) null else data.getInt("uid"),
                    )
                }
                val evidence = linkedMapOf<Int, List<String>>()
                json.optJSONObject("evidence")?.let { data ->
                    data.keys().forEach { key ->
                        val id = key.toIntOrNull() ?: return@forEach
                        val values = data.optJSONArray(key) ?: return@forEach
                        evidence[id] = List(minOf(values.length(), TrackerSignatureIndex.MAX_EVIDENCE_PER_TRACKER)) {
                            values.getString(it).take(4200)
                        }
                    }
                }
                StoredTrackerScan(fingerprint, TrackerScanner.ScanResult.Success(
                    definitions.filter { it.id in ids }.sortedBy { it.name.lowercase() }, json.getBoolean("complete"),
                    json.getLong("scanned"), ids(json.getJSONArray("added")), ids(json.getJSONArray("removed")),
                    evidence, inspection, fingerprint.versionCode, fingerprint.databaseStamp, fingerprint.installationStamp(),
                ))
            }
        } catch (_: Exception) { null }

        private fun ids(array: JSONArray): Set<Int> {
            require(array.length() <= 10_000)
            return (0 until array.length()).mapTo(linkedSetOf()) { array.getInt(it) }
        }
        private fun JSONObject.nullableString(name: String): String? = if (isNull(name)) null else getString(name)
    }
}

/** Input entry sizes can be absent or dishonest. Bound the actual bytes read as well. */
internal fun InputStream.readBytesBounded(maxBytes: Int, checkCancelled: () -> Unit = {}): ByteArray? {
    val buffer = ByteArray(16 * 1024)
    val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
    var total = 0
    while (true) {
        checkCancelled()
        val count = read(buffer, 0, minOf(buffer.size, maxBytes - total + 1))
        if (count < 0) return output.toByteArray()
        if (count == 0) continue
        total += count
        if (total > maxBytes) return null
        output.write(buffer, 0, count)
    }
}

/** Inflate DEX into an app-private, bounded temporary file rather than allocating a
 * full DEX and a second copy on the managed heap (16 MiB on some API 29 devices).
 * A failed or oversized entry is incomplete; it never becomes a clean scan.
 * The buffer is scoped to the reader; the file is removed even on cancellation. */
internal fun <T> InputStream.withBoundedDexBuffer(
    cacheDir: File, maxBytes: Int, checkCancelled: () -> Unit = {}, readDex: (ByteBuffer) -> T,
): T? {
    require(maxBytes >= 0)
    val temp = File.createTempFile("tracker-dex-", ".tmp", cacheDir)
    try {
        RandomAccessFile(temp, "rw").use { file ->
            val chunk = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                checkCancelled()
                val count = read(chunk, 0, minOf(chunk.size, maxBytes - total + 1))
                if (count < 0) break
                if (count == 0) continue
                if (count > maxBytes - total) return null
                file.write(chunk, 0, count)
                total += count
            }
            checkCancelled()
            val bytes = if (total == 0) ByteBuffer.allocate(0)
                else file.channel.map(FileChannel.MapMode.READ_ONLY, 0, total.toLong())
            return readDex(bytes)
        }
    } finally {
        temp.delete()
    }
}
