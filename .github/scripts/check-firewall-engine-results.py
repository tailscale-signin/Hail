#!/usr/bin/env python3
"""Require every firewall engine acceptance case to finish exactly once and pass."""
import argparse
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

CLASS = "com.aistra.hail.utils.FirewallNetworkTest"
EXPECTED = (
    "partialActivationPreservesSelectionAndPendingRequests",
    "reconciliationCompletesPendingChangesAndPreservesOtherRules",
    "foregroundWatcherRestartsAfterItsStreamStops",
    "freezingOwnsOnlyTheAutomaticRuleAndThawPreservesManualRules",
)


def check(log: Path, report: Path) -> bool:
    bundle = {}
    records = {name: [] for name in EXPECTED}
    completions = []
    for raw in log.read_text().splitlines():
        line = raw.strip()
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, separator, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            if separator:
                bundle[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(": ", 1)[1])
            if code != 1 and bundle.get("class") == CLASS and bundle.get("test") in records:
                records[bundle["test"]].append(code)
            bundle.clear()
        elif line.startswith("INSTRUMENTATION_CODE: "):
            completions.append(int(line.split(": ", 1)[1]))

    passed = completions == [-1] and all(codes == [0] for codes in records.values())
    report.mkdir(parents=True, exist_ok=True)
    evidence = {
        "schemaVersion": 1,
        "passed": passed,
        "instrumentationCompletions": completions,
        "cases": [{"class": CLASS, "method": name, "statuses": codes, "passed": codes == [0]}
                  for name, codes in records.items()],
        "scope": "Live UID policy, persisted requests, incremental recovery, automatic ownership and watcher stream restart",
        "physicalNetworkTrafficValidated": False,
        "shizukuServerDeathValidated": False,
    }
    (report / "engine-results.json").write_text(json.dumps(evidence, indent=2) + "\n")
    suite = ET.Element("testsuite", name="Hail.FirewallEngine", tests=str(len(records)),
                       failures=str(sum(codes != [0] for codes in records.values())))
    for name, codes in records.items():
        case = ET.SubElement(suite, "testcase", classname=CLASS, name=name)
        if codes != [0]:
            message = "Missing completion" if not codes else f"Expected one success; observed {codes}"
            ET.SubElement(case, "failure", message=message)
            print(f"{name}: {message}", file=sys.stderr)
    if completions != [-1]:
        ET.SubElement(suite, "error", message=f"Invalid runner completion: {completions}")
    ET.ElementTree(suite).write(report / "TEST-firewall-engine.xml", encoding="utf-8", xml_declaration=True)
    return passed


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    if not check(args.log, args.report):
        raise SystemExit("Firewall engine acceptance did not complete successfully.")
    print(f"Verified all {len(EXPECTED)} firewall engine acceptance cases.")


if __name__ == "__main__":
    main()
