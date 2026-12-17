#!/usr/bin/env python3
"""Require complete platform execution and bind conditional SDK exceptions to real cases."""
import argparse
import hashlib
import json
from pathlib import Path

BASE_CASES = {
    "com.aistra.hail.utils.ShizukuCompatibilityTest#shizukuListenersCanBeAddedAndRemovedOnSupportedAndroidVersions",
    "com.aistra.hail.utils.PlatformCompatibilityTest#mainActivityStartsAndOwnMetadataRemainsReadable",
    "com.aistra.hail.utils.PlatformCompatibilityTest#installedComponentsPreservePermissionBoundary",
}
INVENTORY_CASE = "com.aistra.hail.utils.PlatformCompatibilityTest#android17AuthorizedInventoryUsesActualRuntimeReturnType"


def check(text, api, process_status, dependencies):
    expected = BASE_CASES | ({INVENTORY_CASE} if api >= 37 else set())
    records = {name: [] for name in sorted(expected)}
    bundle, completions, problems = {}, [], []
    for line in text.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, sep, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            if sep:
                bundle[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            try:
                code = int(line.split(": ", 1)[1])
            except ValueError:
                problems.append("Invalid instrumentation status code")
                bundle.clear()
                continue
            if code != 1 and bundle.get("test"):
                name = bundle.get("class", "") + "#" + bundle["test"]
                if name in records:
                    records[name].append(code)
                else:
                    problems.append("Unexpected completed case: " + name)
            bundle.clear()
        elif line.startswith("INSTRUMENTATION_CODE: "):
            try:
                completions.append(int(line.split(": ", 1)[1]))
            except ValueError:
                problems.append("Invalid instrumentation completion code")
    if api not in (23, 37):
        problems.append("No required platform lane is defined for this API")
    if process_status != 0 or completions != [-1]:
        problems.append("Runner did not finish exactly once with success")
    if any(codes != [0] for codes in records.values()):
        problems.append("Expected cases failed, skipped, repeated or did not complete")

    metadata_status = dependencies.get("status")
    gates = dependencies.get("requiredRuntimeGates")
    if dependencies.get("schema") != 2 or dependencies.get("appMinSdk") != 23:
        problems.append("Unexpected dependency qualification schema or app minimum SDK")
    if metadata_status not in ("PASS", "CONDITIONAL_RUNTIME_GATE_REQUIRED"):
        problems.append("Dependency metadata qualification did not succeed conditionally or completely")
    if not isinstance(gates, list):
        problems.append("Dependency runtime gate list is missing")
        gates = []
    if (metadata_status == "CONDITIONAL_RUNTIME_GATE_REQUIRED") != bool(gates):
        problems.append("Conditional dependency status and required gates disagree")

    qualified = []
    seen_gates = set()
    for gate in gates:
        if not isinstance(gate, dict):
            problems.append("Malformed conditional dependency gate")
            continue
        target_api, cases = gate.get("api"), gate.get("requiredCases")
        coordinate = gate.get("coordinate")
        allowed = BASE_CASES | ({INVENTORY_CASE} if target_api == 37 else set())
        if (type(target_api) is not int or target_api not in (23, 37)
                or gate.get("job") != f"verify_platform_api_{target_api}"
                or not isinstance(coordinate, str) or not coordinate
                or not isinstance(cases, list) or not cases
                or any(not isinstance(case, str) or case not in allowed for case in cases)
                or len(set(cases)) != len(cases)):
            problems.append("Conditional dependency gate has no matching mandatory platform cases")
            continue
        identity = (coordinate, target_api)
        if identity in seen_gates:
            problems.append("Duplicate conditional dependency gate")
            continue
        seen_gates.add(identity)
        passed_here = target_api == api and all(records.get(case) == [0] for case in cases)
        qualified.append({
            "coordinate": coordinate, "api": target_api, "job": gate["job"],
            "requiredCases": cases,
            "status": ("PASSED" if passed_here else "FAILED") if target_api == api
                      else "REQUIRED_IN_SEPARATE_API_LANE",
        })
        if target_api == api and not passed_here:
            problems.append("Conditional dependency runtime evidence is incomplete: " + coordinate)
    return {
        "api": api, "passed": not problems, "cases": records,
        "runnerCompletions": completions, "dependencyMetadataStatus": metadata_status,
        "dependencyRuntimeGates": qualified, "problems": problems,
        "scope": "startup, listener library, manifest boundary; authorized inventory on API37 only",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    parser.add_argument("api", type=int)
    parser.add_argument("process_status", type=int)
    parser.add_argument("dependencies", type=Path)
    args = parser.parse_args()
    dependency_bytes = args.dependencies.read_bytes()
    result = check((args.report / "runner.txt").read_text(), args.api, args.process_status,
                   json.loads(dependency_bytes))
    result["dependencyReportSha256"] = hashlib.sha256(dependency_bytes).hexdigest()
    result["apkChecksums"] = (args.report / "candidate-apks.sha256").read_text()
    result["firmware"] = (args.report / "firmware.txt").read_text().strip()
    (args.report / "dependency-qualification.json").write_bytes(dependency_bytes)
    (args.report / "results.json").write_text(json.dumps(result, indent=2) + "\n")
    if not result["passed"]:
        raise SystemExit("Platform qualification failed: " + "; ".join(result["problems"]))


if __name__ == "__main__":
    main()
