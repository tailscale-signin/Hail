#!/usr/bin/env python3
"""Verify a Hail full-release APK against the fork's established signer."""
import argparse
import hashlib
from pathlib import Path
import re
import subprocess

SIGNER_SHA256 = "7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e"
PACKAGE = "com.aistra.hail"


def verify_certificate(report):
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)\s*$", report, re.M)
    if [value.lower() for value in fingerprints] != [SIGNER_SHA256]:
        raise ValueError("APK must have exactly the established Hail signing certificate")
    for scheme in ("v1 scheme (JAR signing)", "v2 scheme (APK Signature Scheme v2)"):
        if f"Verified using {scheme}: true" not in report.splitlines():
            raise ValueError(f"Required APK signature missing: {scheme}")


def verify_badging(report, version):
    line = report.splitlines()[0] if report else ""
    if not line.startswith("package:"):
        raise ValueError("Missing APK package metadata")
    fields = dict(re.findall(r"(\w+)='([^']*)'", line))
    if fields.get("name") != PACKAGE:
        raise ValueError("Unexpected APK application ID")
    if version is not None and fields.get("versionName") != version:
        raise ValueError("APK version does not match release")
    if not fields.get("versionCode", "").isdigit():
        raise ValueError("Missing APK version code")


def verify_checksum(apk, checksum):
    expected = hashlib.sha256(apk.read_bytes()).hexdigest()
    if checksum.read_text() != f"{expected}  {apk.name}\n":
        raise ValueError("APK checksum or filename does not match")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--tools", type=Path, required=True, help="Android build-tools directory")
    parser.add_argument("--version")
    parser.add_argument("--checksum", type=Path)
    args = parser.parse_args()
    if args.checksum:
        verify_checksum(args.apk, args.checksum)
    report = subprocess.check_output(
        [str(args.tools / "apksigner"), "verify", "--verbose", "--print-certs", str(args.apk)], text=True
    )
    verify_certificate(report)
    badging = subprocess.check_output([str(args.tools / "aapt2"), "dump", "badging", str(args.apk)], text=True)
    verify_badging(badging, args.version)
    print(f"Verified {args.apk.name} with the established Hail signer")


if __name__ == "__main__":
    main()
