#!/usr/bin/env python3
"""Audit the actual resolved AAR manifests; keep runtime and test SDK floors distinct."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import zipfile

ANDROID = "{http://schemas.android.com/apk/res/android}"


def inspect_aar(path):
    path = Path(path)
    result = {"sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
    with zipfile.ZipFile(path) as archive:
        manifest = archive.read("AndroidManifest.xml")
        if b"<!DOCTYPE" in manifest or b"<!ENTITY" in manifest:
            raise ValueError("Unexpected XML declaration in dependency manifest")
        root = ET.fromstring(manifest)
        sdk = root.find("uses-sdk")
        value = "1" if sdk is None else sdk.get(ANDROID + "minSdkVersion", "1")
        if not value.isdecimal():
            raise ValueError(f"Unresolved minimum SDK: {value}")
        result["minSdk"] = int(value)
        metadata = "META-INF/com/android/build/gradle/aar-metadata.properties"
        result["aarMetadata"] = {}
        if metadata in archive.namelist():
            for line in archive.read(metadata).decode("utf-8").splitlines():
                if "=" in line and not line.lstrip().startswith(("#", "!")):
                    key, value = line.split("=", 1)
                    result["aarMetadata"][key.strip()] = value.strip()
    return result


def qualify(rows, min_sdk):
    records, problems = [], []
    required = {"releaseRuntimeClasspath", "debugAndroidTestRuntimeClasspath"}
    found = set()
    for row in rows:
        if row["type"] != "aar":
            continue
        config = row["configuration"]
        found.add(config)
        record = {"configuration": config, "coordinate": row["coordinate"]}
        try:
            record.update(inspect_aar(row["path"]))
            record["scope"] = "runtime" if config == "releaseRuntimeClasspath" else "instrumentation"
            record["status"] = "COMPATIBLE_MIN_SDK" if record["minSdk"] <= min_sdk else "HIGHER_MIN_SDK"
            if config == "releaseRuntimeClasspath" and record["minSdk"] > min_sdk:
                problems.append(f"Runtime {row['coordinate']} requires API {record['minSdk']}")
        except (OSError, ValueError, KeyError, ET.ParseError, zipfile.BadZipFile) as error:
            record.update(status="UNKNOWN", error=str(error))
            problems.append(f"Could not audit {row['coordinate']}: {error}")
        records.append(record)
    for missing in sorted(required - found):
        problems.append(f"No AAR artifacts were inspected for {missing}")
    return {"schema": 1, "appMinSdk": min_sdk, "status": "PASS" if not problems else "FAILED",
            "scope": "Resolved AAR metadata only; runtime execution remains a separate gate",
            "artifacts": records, "problems": problems}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inventory", type=Path)
    parser.add_argument("--min-sdk", type=int, default=23)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    with args.inventory.open() as stream:
        result = qualify(list(csv.DictReader(stream, delimiter="\t")), args.min_sdk)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + "\n")
    print(f"{result['status']}: audited {len(result['artifacts'])} resolved AARs")
    for problem in result["problems"]:
        print(problem, file=sys.stderr)
    return 0 if result["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
