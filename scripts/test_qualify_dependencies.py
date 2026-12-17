import copy
import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("qualify", Path(__file__).with_name("qualify-dependencies.py"))
qualify = importlib.util.module_from_spec(spec)
spec.loader.exec_module(qualify)


class DependencyQualificationTest(unittest.TestCase):
    def test_runtime_and_test_floors_are_separate(self):
        with tempfile.TemporaryDirectory() as directory:
            rows = []
            for config, sdk in (("releaseRuntimeClasspath", 23), ("debugAndroidTestRuntimeClasspath", 24)):
                path = Path(directory) / f"{config}.aar"
                with zipfile.ZipFile(path, "w") as archive:
                    archive.writestr("AndroidManifest.xml", f'<manifest xmlns:android="http://schemas.android.com/apk/res/android"><uses-sdk android:minSdkVersion="{sdk}"/></manifest>')
                    archive.writestr("META-INF/com/android/build/gradle/aar-metadata.properties", "minCompileSdk=36\nminAgpVersion=9.0.0\n")
                rows.append(dict(configuration=config, coordinate=f"test:fixture:{sdk}", type="aar", path=str(path)))
            result = qualify.qualify(rows, 23)
            self.assertEqual("PASS", result["status"])
            self.assertEqual([], result["requiredRuntimeGates"])
            self.assertEqual("HIGHER_MIN_SDK", result["artifacts"][1]["status"])
            self.assertEqual("36", result["artifacts"][0]["aarMetadata"]["minCompileSdk"])
            rows[0]["path"] = rows[1]["path"]
            self.assertEqual("FAILED", qualify.qualify(rows, 23)["status"])

    def test_missing_or_invalid_evidence_never_passes(self):
        self.assertEqual("FAILED", qualify.qualify([], 23)["status"])
        row = dict(configuration="releaseRuntimeClasspath", coordinate="test:missing:1", type="aar", path="/unavailable.aar")
        result = qualify.qualify([row], 23)
        self.assertEqual("UNKNOWN", result["artifacts"][0]["status"])
        self.assertEqual("FAILED", result["status"])

    def test_unresolved_manifest_sdk_is_unknown(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "unresolved.aar"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("AndroidManifest.xml", '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><uses-sdk android:minSdkVersion="${sdk}"/></manifest>')
            with self.assertRaises(ValueError):
                qualify.inspect_aar(path)


class SdkExceptionQualificationTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.policy = self.root / "exceptions.json"
        self.policy_contents = json.loads(Path(__file__).with_name("dependency-sdk-exceptions.json").read_text())
        self.policy.write_text(json.dumps(self.policy_contents))
        self.manifest = self.root / "AndroidManifest.xml"
        self.write_manifest()
        self.runtime = self.row("releaseRuntimeClasspath", "dev.rikka.shizuku:api:13.1.5", 24, "rikka.shizuku.api")
        self.instrumentation = self.row("debugAndroidTestRuntimeClasspath", "test:runner:1", 24, "test.runner")
        self.rows = [self.runtime, self.instrumentation]

    def row(self, configuration, coordinate, sdk, package):
        path = self.root / f"{configuration}-{coordinate.replace(':', '-')}.aar"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("AndroidManifest.xml", f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}"><uses-sdk android:minSdkVersion="{sdk}"/></manifest>')
        return dict(configuration=configuration, coordinate=coordinate, type="aar", path=str(path))

    def write_manifest(self, overrides="rikka.shizuku.api, com.rosan.dhizuku.api"):
        self.manifest.write_text(f'<manifest xmlns:tools="http://schemas.android.com/tools"><uses-sdk tools:overrideLibrary="{overrides}"/></manifest>')

    def audit(self, rows=None, min_sdk=23):
        return qualify.qualify(self.rows if rows is None else rows, min_sdk, self.policy, self.manifest)

    def test_exact_exception_is_conditional_and_binds_real_case_names_and_evidence(self):
        result = self.audit()
        self.assertEqual(2, result["schema"])
        self.assertEqual("CONDITIONAL_RUNTIME_GATE_REQUIRED", result["status"])
        self.assertEqual("CONDITIONAL_RUNTIME_GATE_REQUIRED", result["artifacts"][0]["status"])
        self.assertEqual("rikka.shizuku.api", result["artifacts"][0]["manifestPackage"])
        self.assertEqual("HIGHER_MIN_SDK", result["artifacts"][1]["status"])
        self.assertEqual([], result["problems"])
        self.assertEqual([{
            "api": 23, "job": "verify_platform_api_23", "coordinate": "dev.rikka.shizuku:api:13.1.5",
            "requiredCases": [
                "com.aistra.hail.utils.ShizukuCompatibilityTest#shizukuListenersCanBeAddedAndRemovedOnSupportedAndroidVersions",
                "com.aistra.hail.utils.PlatformCompatibilityTest#mainActivityStartsAndOwnMetadataRemainsReadable",
                "com.aistra.hail.utils.PlatformCompatibilityTest#installedComponentsPreservePermissionBoundary",
            ],
        }], result["requiredRuntimeGates"])
        self.assertEqual(hashlib.sha256(self.policy.read_bytes()).hexdigest(), result["exceptionPolicySha256"])
        self.assertEqual(hashlib.sha256(self.manifest.read_bytes()).hexdigest(), result["appManifestSha256"])

    def test_explicit_policy_and_manifest_are_both_required(self):
        for policy, manifest in ((None, None), (self.policy, None), (None, self.manifest)):
            with self.subTest(policy=policy, manifest=manifest):
                self.assertEqual("FAILED", qualify.qualify(self.rows, 23, policy, manifest)["status"])
        self.assertEqual("FAILED", qualify.qualify(self.rows, 23, self.root / "missing.json", self.manifest)["status"])
        self.assertEqual("FAILED", qualify.qualify(self.rows, 23, self.policy, self.root / "missing.xml")["status"])

    def test_changed_resolved_coordinate_or_version_is_not_approved(self):
        for coordinate in ("dev.rikka.shizuku:api:13.1.6", "dev.rikka.shizuku:provider:13.1.5", "other:api:13.1.5"):
            with self.subTest(coordinate=coordinate):
                rows = [dict(self.runtime, coordinate=coordinate), self.instrumentation]
                self.assertEqual("FAILED", self.audit(rows)["status"])

    def test_changed_resolved_sdk_or_manifest_package_fails_even_if_floor_is_lower(self):
        for sdk, package in ((23, "rikka.shizuku.api"), (25, "rikka.shizuku.api"), (24, "rikka.shizuku.other"), (24, "")):
            with self.subTest(sdk=sdk, package=package):
                row = self.row("releaseRuntimeClasspath", "dev.rikka.shizuku:api:13.1.5", sdk, package)
                result = self.audit([row, self.instrumentation])
                self.assertEqual("FAILED", result["status"])
                self.assertEqual("SDK_EXCEPTION_MISMATCH", result["artifacts"][0]["status"])
                self.assertEqual([], result["requiredRuntimeGates"])

    def test_changed_policy_cannot_authorize_a_new_contract(self):
        changes = {
            "coordinate": "dev.rikka.shizuku:api:13.1.6", "manifestPackage": "com.rosan.dhizuku.api",
            "libraryMinSdk": 25, "appMinSdk": 24, "id": "unknown-exception",
            "evidence": "different.md", "unrecognized": True,
        }
        for key, value in changes.items():
            with self.subTest(field=key):
                policy = copy.deepcopy(self.policy_contents)
                policy["exceptions"][0][key] = value
                self.policy.write_text(json.dumps(policy))
                self.assertEqual("FAILED", self.audit()["status"])

    def test_unknown_duplicate_and_empty_exception_declarations_fail(self):
        unknown = copy.deepcopy(self.policy_contents["exceptions"][0])
        unknown["coordinate"] = "com.rosan.dhizuku:api:2.6.0"
        known = self.policy_contents["exceptions"][0]
        policies = (
            {"schema": 1, "exceptions": [known, unknown]},
            {"schema": 1, "exceptions": [known, known]},
            {"schema": 1, "exceptions": []},
            {"schema": True, "exceptions": [known]},
            {"schema": 2, "exceptions": [known]},
            {"schema": 1, "exceptions": [known], "ignoreUnknown": True},
        )
        for policy in policies:
            with self.subTest(policy=policy):
                self.policy.write_text(json.dumps(policy))
                self.assertEqual("FAILED", self.audit()["status"])
        self.policy.write_text('{"schema":1,"schema":1,"exceptions":[]}')
        self.assertEqual("FAILED", self.audit()["status"])

    def test_runtime_gate_cannot_be_removed_or_replaced_by_another_api_or_case(self):
        for key, value in (("api", 24), ("job", "optional"), ("requiredCases", []),
                           ("requiredCases", ["com.example.FakeTest#passed"])):
            with self.subTest(field=key):
                policy = copy.deepcopy(self.policy_contents)
                policy["exceptions"][0]["requiredRuntimeGate"][key] = value
                self.policy.write_text(json.dumps(policy))
                self.assertEqual("FAILED", self.audit()["status"])

    def test_app_manifest_must_explicitly_match_package_and_tools_namespace(self):
        for overrides in ("", "*", "rikka.shizuku", "rikka.shizuku.api.other", "com.rosan.dhizuku.api",
                          "rikka.shizuku.api,", "rikka.shizuku.api,rikka.shizuku.api"):
            with self.subTest(overrides=overrides):
                self.write_manifest(overrides)
                self.assertEqual("FAILED", self.audit()["status"])
        self.manifest.write_text('<manifest><uses-sdk overrideLibrary="rikka.shizuku.api"/></manifest>')
        self.assertEqual("FAILED", self.audit()["status"])
        self.manifest.write_text('<manifest xmlns:tools="http://schemas.android.com/tools"><uses-sdk tools:overrideLibrary="rikka.shizuku.api"/><uses-sdk/></manifest>')
        self.assertEqual("FAILED", self.audit()["status"])

    def test_app_min_sdk_cannot_be_changed_by_policy_or_manifest(self):
        self.assertEqual("FAILED", self.audit(min_sdk=24)["status"])
        self.manifest.write_text('<manifest xmlns:tools="http://schemas.android.com/tools" xmlns:android="http://schemas.android.com/apk/res/android"><uses-sdk tools:overrideLibrary="rikka.shizuku.api" android:minSdkVersion="24"/></manifest>')
        self.assertEqual("FAILED", self.audit()["status"])

    def test_other_explicit_manifest_override_does_not_authorize_a_higher_runtime_sdk(self):
        other = self.row("releaseRuntimeClasspath", "com.rosan.dhizuku:api:2.6.0", 24, "com.rosan.dhizuku.api")
        result = self.audit(self.rows + [other])
        self.assertEqual("FAILED", result["status"])
        self.assertEqual("HIGHER_MIN_SDK", result["artifacts"][2]["status"])

    def test_unused_exception_or_instrumentation_only_match_fails(self):
        self.assertEqual("FAILED", self.audit([self.instrumentation])["status"])
        normal = self.row("releaseRuntimeClasspath", "test:ordinary:1", 23, "test.ordinary")
        self.assertEqual("FAILED", self.audit([normal, dict(self.runtime, configuration="debugAndroidTestRuntimeClasspath")])["status"])

    def test_malformed_or_entity_manifests_do_not_enable_exception(self):
        for contents in ("<broken", '<!DOCTYPE manifest [<!ENTITY name "rikka.shizuku.api">]><manifest/>'):
            with self.subTest(contents=contents):
                self.manifest.write_text(contents)
                self.assertEqual("FAILED", self.audit()["status"])

    def test_cli_allows_only_conditional_candidate_progress_and_reports_it(self):
        inventory = self.root / "inventory.tsv"
        inventory.write_text("configuration\tcoordinate\ttype\tpath\n" + "".join(
            "\t".join(row[key] for key in ("configuration", "coordinate", "type", "path")) + "\n" for row in self.rows))
        output = self.root / "report.json"
        command = [sys.executable, str(Path(__file__).with_name("qualify-dependencies.py")), str(inventory),
                   "--exception-policy", str(self.policy), "--app-manifest", str(self.manifest), "--output", str(output)]
        conditional = subprocess.run(command, capture_output=True, text=True)
        self.assertEqual(0, conditional.returncode, conditional.stderr)
        self.assertIn("CONDITIONAL_RUNTIME_GATE_REQUIRED", conditional.stdout)
        self.assertEqual("CONDITIONAL_RUNTIME_GATE_REQUIRED", json.loads(output.read_text())["status"])
        self.write_manifest("com.rosan.dhizuku.api")
        failed = subprocess.run(command, capture_output=True, text=True)
        self.assertEqual(1, failed.returncode)
        self.assertEqual("FAILED", json.loads(output.read_text())["status"])


if __name__ == "__main__":
    unittest.main()
