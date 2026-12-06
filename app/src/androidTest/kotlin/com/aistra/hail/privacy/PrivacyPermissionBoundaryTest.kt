package com.aistra.hail.privacy

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistra.hail.app.HailApi
import com.aistra.hail.utils.HShell
import com.aistra.hail.utils.HShizuku
import com.aistra.hail.app.AppManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Checks the installed merged APK without requesting any privileged identity. */
@RunWith(AndroidJUnit4::class)
class PrivacyPermissionBoundaryTest {
    @Test fun installedManifestDoesNotRequestPermissionMutationAuthority() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val requested = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toSet()
        val denied = setOf(
            "android.permission.GRANT_RUNTIME_PERMISSIONS",
            "android.permission.REVOKE_RUNTIME_PERMISSIONS",
            "android.permission.ADJUST_RUNTIME_PERMISSIONS_POLICY",
            "android.permission.MANAGE_APP_OPS_MODES",
            "android.permission.MANAGE_APP_OPS_RESTRICTIONS",
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.MANAGE_ROLE_HOLDERS",
            "android.permission.MANAGE_DEVICE_POLICY_RUNTIME_PERMISSIONS"
        )
        assertTrue("Forbidden authorities in installed APK: ${requested.intersect(denied)}",
            requested.intersect(denied).isEmpty())
    }

    @Test fun legacyTerminalAndGenericGrantCannotBeCalled() {
        for (type in listOf(AppManager::class.java, HShell::class.java, HShizuku::class.java)) {
            assertFalse("${type.simpleName} must not expose arbitrary commands",
                type.declaredMethods.any { it.name == "execute" })
        }
        assertFalse(HShell::class.java.declaredMethods.any { it.name == "grantPermission" })
        val selfGrant = HShell::class.java.getDeclaredMethod("grantSelfFreezePermission")
        assertEquals("Self-freeze authorization must not accept a package or permission", 0, selfGrant.parameterTypes.size)
    }

    @Test fun exportedApiRejectsPermissionAndShellActions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val requests = listOf(
            Intent("${context.packageName}.action.GRANT_PERMISSION"),
            Intent("${context.packageName}.action.REVOKE_PERMISSION"),
            Intent("${context.packageName}.action.EXECUTE"),
            Intent(Intent.ACTION_VIEW, Uri.parse("hail://grant?package=com.example.target")),
            Intent(Intent.ACTION_VIEW, Uri.parse("hail://execute?command=pm%20grant"))
        )
        for (request in requests) {
            try {
                HailApi.parse(request)
                fail("Unexpected accepted permission/shell action: $request")
            } catch (_: IllegalArgumentException) {
                // The public action allowlist rejects it before a backend is selected.
            }
        }
    }
}
