import importlib.util
from pathlib import Path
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


if __name__ == "__main__":
    unittest.main()
