import hashlib
from pathlib import Path
import tempfile
import unittest

from verify_release_signer import SIGNER_SHA256, verify_badging, verify_certificate, verify_checksum


class ReleaseSignerTest(unittest.TestCase):
    def report(self, fingerprint=SIGNER_SHA256):
        return ("Verified using v1 scheme (JAR signing): true\n"
                "Verified using v2 scheme (APK Signature Scheme v2): true\n"
                f"Signer #1 certificate SHA-256 digest: {fingerprint}\n")

    def test_signer(self):
        verify_certificate(self.report())
        with self.assertRaises(ValueError):
            verify_certificate(self.report("0" * 64))
        with self.assertRaises(ValueError):
            verify_certificate(self.report() + f"Signer #2 certificate SHA-256 digest: {SIGNER_SHA256}\n")
        with self.assertRaises(ValueError):
            verify_certificate(self.report().replace("v2): true", "v2): false"))

    def test_package_and_version(self):
        report = "package: name='com.aistra.hail' versionCode='72' versionName='1.13.35'\n"
        verify_badging(report, "1.13.35")
        for bad in ("1.13.34", ""):
            with self.assertRaises(ValueError):
                verify_badging(report, bad)
        with self.assertRaises(ValueError):
            verify_badging(report.replace("com.aistra.hail", "other.app"), None)

    def test_checksum(self):
        with tempfile.TemporaryDirectory() as folder:
            apk = Path(folder) / "Hail.apk"
            checksum = Path(folder) / "Hail.apk.sha256"
            apk.write_bytes(b"test")
            checksum.write_text(hashlib.sha256(b"test").hexdigest() + "  Hail.apk\n")
            verify_checksum(apk, checksum)
            apk.write_bytes(b"changed")
            with self.assertRaises(ValueError):
                verify_checksum(apk, checksum)


if __name__ == "__main__":
    unittest.main()
