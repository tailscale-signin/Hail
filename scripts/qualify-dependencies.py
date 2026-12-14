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
TOOLS = "{http://schemas.android.com/tools}"
CONDITIONAL = "CONDITIONAL_RUNTIME_GATE_REQUIRED"

# This is an audited compatibility contract, not a general overrideLibrary bypass.
# Adding/changing an exception requires updating this contract, its checked-in policy,
# and the actual runtime gate. Merely adding a manifest package never qualifies it.
APPROVED_EXCEPTION = {
    "id": "shizuku-api-13.1.5-api23",
    "coordinate": "dev.rikka.shizuku:api:13.1.5",
    "manifestPackage": "rikka.shizuku.api",
    "libraryMinSdk": 24,
    "appMinSdk": 23,
    "requiredRuntimeGate": {
        "api": 23,
        "job": "verify_platform_api_23",
        "requiredCases": [
            "com.aistra.hail.utils.ShizukuCompatibilityTest#shizukuListenersCanBeAddedAndRemovedOnSupportedAndroidVersions",
            "com.aistra.hail.utils.PlatformCompatibilityTest#mainActivityStartsAndOwnMetadataRemainsReadable",
            "com.aistra.hail.utils.PlatformCompatibilityTest#installedComponentsPreservePermissionBoundary",
        ],
    },
    "evidence": "docs/android-shizuku-compatibility.md",
}


def parse_manifest(contents):
    if b"<!DOCTYPE" in contents or b"<!ENTITY" in contents:
        raise ValueError("Unexpected XML declaration in manifest")
    root = ET.fromstring(contents)
    if root.tag != "manifest" or len(root.findall("uses-sdk")) > 1:
        raise ValueError("Expected one Android manifest with at most one uses-sdk element")
    return root


def unique_json_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate exception-policy field: {key}")
        result[key] = value
    return result


def inspect_exception_policy(policy_path, manifest_path, min_sdk):
    if policy_path is None or manifest_path is None:
        raise ValueError("Both --exception-policy and --app-manifest are required for an SDK exception")
    policy_bytes = Path(policy_path).read_bytes()
    policy = json.loads(policy_bytes, object_pairs_hook=unique_json_object)
    if (not isinstance(policy, dict) or set(policy) != {"schema", "exceptions"}
            or type(policy["schema"]) is not int or policy["schema"] != 1
            or not isinstance(policy["exceptions"], list) or len(policy["exceptions"]) != 1):
        raise ValueError("Unknown or incomplete exception-policy schema")
    # JSON comparison also rejects type substitutions such as true for integer 1.
    exception = policy["exceptions"][0]
    if json.dumps(exception, sort_keys=True) != json.dumps(APPROVED_EXCEPTION, sort_keys=True):
        raise ValueError("Unknown or changed SDK exception; an audited code contract is required")
    if min_sdk != exception["appMinSdk"]:
        raise ValueError("SDK exception does not match the application's minimum SDK")
    manifest_bytes = Path(manifest_path).read_bytes()
    manifest = parse_manifest(manifest_bytes)
    sdk = manifest.find("uses-sdk")
    overrides = [] if sdk is None else [value.strip() for value in sdk.get(TOOLS + "overrideLibrary", "").split(",")]
    if exception["manifestPackage"] not in overrides or not all(overrides) or len(set(overrides)) != len(overrides):
        raise ValueError("App manifest does not explicitly override the exact approved library package")
    declared_sdk = sdk.get(ANDROID + "minSdkVersion")
    if declared_sdk is not None and declared_sdk != str(min_sdk):
        raise ValueError("App manifest minimum SDK disagrees with the audited application minimum SDK")
    return exception, {
        "exceptionPolicySha256": hashlib.sha256(policy_bytes).hexdigest(),
        "appManifestSha256": hashlib.sha256(manifest_bytes).hexdigest(),
    }


def inspect_aar(path):
    path = Path(path)
    result = {"sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
    with zipfile.ZipFile(path) as archive:
        root = parse_manifest(archive.read("AndroidManifest.xml"))
        result["manifestPackage"] = root.get("package")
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


def qualify(rows, min_sdk, exception_policy=None, app_manifest=None):
    records, problems = [], []
    exception, policy_evidence, gates = None, {}, []
    exception_seen = False
    if exception_policy is not None or app_manifest is not None:
        try:
            exception, policy_evidence = inspect_exception_policy(exception_policy, app_manifest, min_sdk)
        except (OSError, ValueError, TypeError, ET.ParseError) as error:
            problems.append(f"Could not validate SDK exception policy: {error}")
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
            if config == "releaseRuntimeClasspath" and exception and record["coordinate"] == exception["coordinate"]:
                exception_seen = True
                if (record["minSdk"] != exception["libraryMinSdk"]
                        or record["manifestPackage"] != exception["manifestPackage"]):
                    record["status"] = "SDK_EXCEPTION_MISMATCH"
                    problems.append(f"Runtime {row['coordinate']} does not match the approved manifest package/minSdk")
                else:
                    record["status"] = CONDITIONAL
                    record["exceptionId"] = exception["id"]
                    gate = dict(exception["requiredRuntimeGate"], coordinate=exception["coordinate"])
                    if gate not in gates:
                        gates.append(gate)
            elif config == "releaseRuntimeClasspath" and record["minSdk"] > min_sdk:
                problems.append(f"Runtime {row['coordinate']} requires API {record['minSdk']}")
        except (OSError, ValueError, KeyError, ET.ParseError, zipfile.BadZipFile) as error:
            record.update(status="UNKNOWN", error=str(error))
            problems.append(f"Could not audit {row['coordinate']}: {error}")
        records.append(record)
    for missing in sorted(required - found):
        problems.append(f"No AAR artifacts were inspected for {missing}")
    if exception and not exception_seen:
        problems.append(f"Approved SDK exception {exception['coordinate']} was not resolved in the runtime inventory")
    status = "FAILED" if problems else CONDITIONAL if gates else "PASS"
    return {"schema": 2, "appMinSdk": min_sdk, "status": status,
            "scope": "Resolved AAR metadata only; runtime execution remains a separate gate",
            "requiredRuntimeGates": gates, **policy_evidence,
            "artifacts": records, "problems": problems}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inventory", type=Path)
    parser.add_argument("--min-sdk", type=int, default=23)
    parser.add_argument("--exception-policy", type=Path)
    parser.add_argument("--app-manifest", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    with args.inventory.open() as stream:
        result = qualify(list(csv.DictReader(stream, delimiter="\t")), args.min_sdk,
                         args.exception_policy, args.app_manifest)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + "\n")
    print(f"{result['status']}: audited {len(result['artifacts'])} resolved AARs")
    for problem in result["problems"]:
        print(problem, file=sys.stderr)
    if result["status"] == CONDITIONAL:
        print("Candidate build may proceed; required API 23 cases must pass on the same candidate before release")
    return 0 if result["status"] in {"PASS", CONDITIONAL} else 1


if __name__ == "__main__":
    raise SystemExit(main())
