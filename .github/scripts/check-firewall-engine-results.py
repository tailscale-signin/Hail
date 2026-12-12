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
    "confirmedAbsentTargetIsSkippedWithoutClaimingProtectionOrLosingSelection",
    "confirmedAbsentSelectionCannotReportProtectionWithoutInstalledTargets",
    "reconciliationCompletesPendingChangesAndPreservesOtherRules",
    "foregroundWatcherRestartsAfterItsStreamStops",
    "profileTileCanEnableWithoutLettingAutomationUndoStop",
    "freezingOwnsOnlyTheAutomaticRuleAndThawPreservesManualRules",
    "focusTrackerWritesUpdateManualVerificationLedger",
    "automaticReconcileInvalidatesExternallyClearedRule",
    "automaticReconcileRepairsDisabledChainWithoutReplayingUidWrites",
    "automaticReconcileUnknownStateDoesNotAcquireAndHonorsExplicitRelease",
)
CI_ONLY = "automaticReconcileRepairsDisabledChainWithoutReplayingUidWrites"
CI_ONLY_REASON = "Direct shared-chain fault injection is restricted to the disposable CI emulator."
PHYSICAL_EXPECTED = tuple(name for name in EXPECTED if name != CI_ONLY)


def check(log: Path, report: Path, suite: str = "ci") -> bool:
    if suite not in ("ci", "physical-device"):
        raise ValueError(f"Unknown acceptance suite: {suite}")
    expected = PHYSICAL_EXPECTED if suite == "physical-device" else EXPECTED
    bundle = {}
    records = {name: [] for name in expected}
    excluded_records = []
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
            elif suite == "physical-device" and bundle.get("class") == CLASS and bundle.get("test") == CI_ONLY:
                excluded_records.append(code)
            bundle.clear()
        elif line.startswith("INSTRUMENTATION_CODE: "):
            completions.append(int(line.split(": ", 1)[1]))

    passed = completions == [-1] and all(codes == [0] for codes in records.values()) and not excluded_records
    report.mkdir(parents=True, exist_ok=True)
    evidence = {
        "schemaVersion": 1,
        "suite": suite,
        "passed": passed,
        "instrumentationCompletions": completions,
        "cases": [{"class": CLASS, "method": name, "statuses": codes, "passed": codes == [0]}
                  for name, codes in records.items()],
        "notRunCases": [{"class": CLASS, "method": CI_ONLY, "reason": CI_ONLY_REASON}]
            if suite == "physical-device" and not excluded_records else [],
        "unexpectedCases": [{"class": CLASS, "method": CI_ONLY, "statuses": excluded_records}]
            if excluded_records else [],
        "scope": "Live UID policy, persisted requests, incremental recovery, automatic ownership, "
                 "drift invalidation, confirmed absence, unavailable requests, unknown package state, foreground verification and watcher stream restart"
                 + ("; shared-chain fault injection is CI-only" if suite == "physical-device" else "; shared-chain repair"),
        "physicalNetworkTrafficValidated": False,
        "shizukuServerDeathValidated": False,
    }
    (report / "engine-results.json").write_text(json.dumps(evidence, indent=2) + "\n")
    xml_suite = ET.Element("testsuite", name="Hail.FirewallEngine." + suite, tests=str(len(records)),
                       failures=str(sum(codes != [0] for codes in records.values())))
    for name, codes in records.items():
        case = ET.SubElement(xml_suite, "testcase", classname=CLASS, name=name)
        if codes != [0]:
            message = "Missing completion" if not codes else f"Expected one success; observed {codes}"
            ET.SubElement(case, "failure", message=message)
            print(f"{name}: {message}", file=sys.stderr)
    if completions != [-1]:
        ET.SubElement(xml_suite, "error", message=f"Invalid runner completion: {completions}")
    if excluded_records:
        message = "A physical-device log must not contain the CI-only shared-chain case"
        ET.SubElement(xml_suite, "error", message=message)
        print(message, file=sys.stderr)
    ET.ElementTree(xml_suite).write(report / "TEST-firewall-engine.xml", encoding="utf-8", xml_declaration=True)
    return passed


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--suite", choices=("ci", "physical-device"), default="ci")
    args = parser.parse_args()
    if not check(args.log, args.report, args.suite):
        raise SystemExit("Firewall engine acceptance did not complete successfully.")
    count = len(PHYSICAL_EXPECTED) if args.suite == "physical-device" else len(EXPECTED)
    print(f"Verified all {count} firewall engine acceptance cases ({args.suite}).")
    if args.suite == "physical-device":
        print(f"Not run: {CI_ONLY}. {CI_ONLY_REASON}")


if __name__ == "__main__":
    main()
