package com.aistra.hail.firewall.trackers

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.File
import java.security.PublicKey
import java.security.cert.CertificateFactory

/** User-selected signed data only. There is no download endpoint, certificate import or key TOFU. */
internal object TrackerCatalogStore {
    private const val FILE = "publisher-tracker-catalog.json"

    @Synchronized
    fun current(context: Context): SignedTrackerCatalog.Verified? = runCatching {
        transaction(context).load().verified(currentSigners(context))
    }.getOrNull() // Missing, corrupt or no-longer-trusted data always falls back to bundled definitions.

    @Synchronized
    fun install(context: Context, bytes: ByteArray): SignedTrackerCatalog.Verified =
        transaction(context).install(bytes, currentSigners(context))

    private fun transaction(context: Context): TrackerCatalogTransaction {
        // Catalog identity belongs to this installation and must not be restored to another APK signer.
        val atomic = AtomicFile(File(context.noBackupFilesDir, FILE))
        return TrackerCatalogTransaction(read = {
            if (!atomic.baseFile.exists() && !File(atomic.baseFile.path + ".bak").exists()) null
            else atomic.openRead().use { input ->
                requireNotNull(input.readBytesBounded(TrackerCatalogArchive.MAX_ARCHIVE_BYTES)) { "Saved catalog exceeds its limit" }
            }
        }, replaceAtomically = { bytes ->
            val output = atomic.startWrite()
            try {
                output.write(bytes)
                atomic.finishWrite(output)
            } catch (error: Throwable) {
                atomic.failWrite(output)
                throw error
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun currentSigners(context: Context): Map<String, PublicKey> {
        val pm = context.packageManager
        val certificates = if (Build.VERSION.SDK_INT >= 28) {
            // apkContentsSigners deliberately excludes historical certificate lineage.
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners.orEmpty()
        } else pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures.orEmpty()
        require(certificates.isNotEmpty()) { "Current Hail publisher identity is unavailable" }
        val factory = CertificateFactory.getInstance("X.509")
        return certificates.map { signature ->
            factory.generateCertificate(ByteArrayInputStream(signature.toByteArray())).publicKey
        }.associateBy(SignedTrackerCatalog::keyId)
    }
}
