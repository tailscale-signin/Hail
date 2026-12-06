"""Adversarial fixtures for the source/manifest guard; no Android runtime required."""
import importlib.util
from pathlib import Path
import tempfile
import unittest


SPEC = importlib.util.spec_from_file_location("privacy_boundary", Path(__file__).with_name("check-privacy-boundary.py"))
BOUNDARY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BOUNDARY)


class PrivacyBoundaryGuardTest(unittest.TestCase):
    def scan_source(self, source, relative="app/src/main/kotlin/com/aistra/hail/utils/HShell.kt"):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / Path(relative).name
            path.write_text(source, encoding="utf-8")
            return BOUNDARY.check_source(path, Path(relative))

    def test_fixed_self_freeze_grant_is_allowed_but_other_targets_are_not(self):
        safe = '''fun grantSelfFreezePermission() = execSU(
            "pm grant $userArg ${app.packageName} android.permission.CHANGE_COMPONENT_ENABLED_STATE"
        ).first == 0'''
        self.assertEqual([], self.scan_source(safe))
        self.assertTrue(self.scan_source(safe.replace("${app.packageName}", "com.example.other")))
        self.assertTrue(self.scan_source(safe.replace("CHANGE_COMPONENT_ENABLED_STATE", "CAMERA")))
        self.assertTrue(self.scan_source(safe.replace("grantSelfFreezePermission()", "grantSelfFreezePermission(packageName: String)")))

    def test_permission_mutations_include_reflection_and_shell(self):
        for source in (
            'pm.getMethod("grantRuntimePermission", String::class.java)',
            'exec("appops set com.example GET_USAGE_STATS deny")',
            'exec("pm revoke com.example android.permission.CAMERA")',
            'Settings.Secure.putString(context.contentResolver, "enabled_accessibility_services", "")',
            'exec("cmd notification disallow_listener com.example/.Listener")',
        ):
            with self.subTest(source=source):
                self.assertTrue(self.scan_source(source))

    def test_typed_freeze_and_read_only_settings_are_allowed(self):
        source = '''
            // Permission setters such as grantRuntimePermission are prohibited.
            exec("pm disable-user --user 0 com.example")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, uid, pkg)
            accessibilityManager.getEnabledAccessibilityServiceList(mask)
            NotificationManagerCompat.getEnabledListenerPackages(context)
            val platformReadbackFlag = "LOCKDOWN_VPN_MATCH"
        '''
        self.assertEqual([], self.scan_source(source))

    def test_privacy_layer_cannot_reach_privileged_command_bridge(self):
        self.assertTrue(self.scan_source(
            'ShizukuCommandClient.execute(args)',
            "app/src/main/kotlin/com/aistra/hail/privacy/PrivacySettings.kt"))

    def test_raw_command_route_cannot_return_under_ui_or_wrapper(self):
        self.assertTrue(self.scan_source('fun execute(command: String) = execSU(command)'))
        self.assertTrue(self.scan_source('AppManager.execute(binding.editText.text.toString())'))

    def test_vpn_services_and_profile_connections_cannot_return(self):
        for source in (
            'import android.net.VpnService',
            'Class.forName("android.net.VpnService")',
            'import android.net.VpnManager',
            'import android.net.Ikev2VpnProfile',
            'network.startProvisionedVpnProfileSession()',
        ):
            with self.subTest(source=source):
                self.assertTrue(self.scan_source(source))

    def test_manifest_rejects_vpn_service_from_any_dependency(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "AndroidManifest.xml"
            prefix = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools"><application>'
            for service in (
                '<service android:name="library.NetworkService" android:permission="android.permission.BIND_VPN_SERVICE" />',
                '<service android:name="library.NetworkService"><intent-filter><action android:name="android.net.VpnService" /></intent-filter></service>',
            ):
                path.write_text(prefix + service + "</application></manifest>")
                self.assertTrue(BOUNDARY.check_manifest(path))
            path.write_text(prefix + '<service android:name="removed.NetworkService" android:permission="android.permission.BIND_VPN_SERVICE" tools:node="remove" /></application></manifest>')
            self.assertEqual([], BOUNDARY.check_manifest(path))

    def test_manifest_checks_built_dependency_permissions_and_removal(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "AndroidManifest.xml"
            prefix = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools">'
            permission = '<uses-permission android:name="android.permission.MANAGE_APP_OPS_MODES" {} />'
            path.write_text(prefix + permission.format("") + "</manifest>")
            self.assertTrue(BOUNDARY.check_manifest(path))
            path.write_text(prefix + permission.format('tools:node="remove"') + "</manifest>")
            self.assertEqual([], BOUNDARY.check_manifest(path))
            path.write_text(prefix + '<uses-permission android:name="android.permission.QUERY_ALL_PACKAGES" /></manifest>')
            self.assertEqual([], BOUNDARY.check_manifest(path))


if __name__ == "__main__":
    unittest.main()
