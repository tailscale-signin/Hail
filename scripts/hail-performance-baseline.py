#!/usr/bin/env python3
"""Read-only Android sampling and evidence-aware Hail cold/warm trial comparison.

Only fixed adb queries are issued. This tool never launches, stops, freezes, resets,
installs, grants permissions, changes app-ops, or resets battery statistics.
"""
import argparse
import collections
import datetime as dt
import hashlib
import json
import math
from pathlib import Path
import re
import subprocess
import sys
import time

SCHEMA = 1
PACKAGES = {"com.aistra.hail", "com.aistra.hail.debug"}
CALL_STEPS = ("android_call", "bulk_write", "inventory", "readback", "lookup",
              "batch_dispatched", "launcher_lookup", "launcher_retry", "permission")
UNKNOWN = {None, "", "UNKNOWN", "unknown", "UNAVAILABLE", "NOT_RUN"}


def utc_now():
    return dt.datetime.now(dt.timezone.utc).isoformat().replace("+00:00", "Z")


def unavailable(reason, status="UNAVAILABLE"):
    return {"status": status, "value": None, "reason": reason}


def measured(value, scope=None):
    result = {"status": "MEASURED", "value": value}
    if scope:
        result["scope"] = scope
    return result


def number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value) and value >= 0


def sha256_file(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def percentile(values, percent):
    """Linear interpolation at rank (n - 1) * p; missing measurements stay missing."""
    values = sorted(float(value) for value in values if isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value))
    if not values:
        return None
    rank = (len(values) - 1) * percent / 100
    low, high = math.floor(rank), math.ceil(rank)
    return values[low] + (values[high] - values[low]) * (rank - low)


def distribution(values):
    values = [value for value in values if isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)]
    return {"n": len(values), "p50": percentile(values, 50), "p95": percentile(values, 95),
            "min": min(values) if values else None, "max": max(values) if values else None,
            "percentileMethod": "linear interpolation, rank=(n-1)*p"}


class ReadOnlyAdb:
    def __init__(self, executable="adb", serial=None, timeout=5):
        self.prefix = [executable] + (["-s", serial] if serial else [])
        self.timeout = timeout

    def query(self, *command):
        # All callers use fixed command tokens; only validated package names and decimal PIDs vary.
        fixed = {("getprop", name) for name in ("ro.build.fingerprint", "ro.product.manufacturer",
                 "ro.product.model", "ro.build.version.release", "ro.build.version.sdk")}
        fixed.update({("settings", "get", "global", "boot_count"), ("cat", "/proc/sys/kernel/random/boot_id"),
                      ("cat", "/proc/uptime"), ("getconf", "CLK_TCK")})
        package_query = len(command) == 2 and command[0] == "pidof" and command[1] in PACKAGES
        process_query = len(command) == 2 and command[0] == "cat" and re.fullmatch(r"/proc/[1-9][0-9]*/(?:stat|status|cmdline)", command[1])
        memory_query = len(command) == 3 and command[:2] == ("dumpsys", "meminfo") and re.fullmatch(r"[1-9][0-9]*", command[2])
        package_dump = len(command) == 3 and command[:2] == ("dumpsys", "package") and command[2] in PACKAGES
        if command not in fixed and not (package_query or process_query or memory_query or package_dump):
            raise ValueError("This command is outside the fixed read-only Hail capture set")
        try:
            reply = subprocess.run(self.prefix + ["shell", *command], capture_output=True,
                                   text=True, errors="replace", timeout=self.timeout, check=False)
        except (OSError, subprocess.TimeoutExpired) as error:
            return unavailable(type(error).__name__)
        if reply.returncode != 0:
            return unavailable("ADB_QUERY_FAILED")
        output = reply.stdout.strip()
        if not output or output.lower() in {"null", "unknown"} or "permission denied" in output.lower():
            return unavailable("VALUE_NOT_READABLE")
        return measured(output)


def value_of(result):
    return result.get("value") if isinstance(result, dict) and result.get("status") == "MEASURED" else None


def integer_query(adb, *command):
    raw = value_of(adb.query(*command))
    return measured(int(raw)) if raw and re.fullmatch(r"[0-9]+", raw) else unavailable("INTEGER_NOT_READABLE")


def proc_stat(raw):
    # comm can contain whitespace or parentheses; Linux fields after the final ') ' begin at field 3.
    _, separator, tail = raw.rpartition(") ")
    fields = tail.split()
    if not separator or len(fields) < 22:
        raise ValueError("Incomplete process stat")
    result = {"userTicks": int(fields[11]), "systemTicks": int(fields[12]),
              "startTicks": int(fields[19]), "virtualBytes": int(fields[20]), "residentPages": int(fields[21])}
    if any(value < 0 for value in result.values()):
        raise ValueError("Invalid process stat")
    return result


def proc_status(raw):
    names = {"VmRSS": "residentKb", "VmHWM": "peakResidentKb", "VmSize": "virtualKb",
             "Threads": "threads", "voluntary_ctxt_switches": "voluntaryContextSwitches",
             "nonvoluntary_ctxt_switches": "involuntaryContextSwitches"}
    result = {}
    for line in raw.splitlines():
        match = re.fullmatch(r"([A-Za-z_]+):\s+([0-9]+)(?:\s+kB)?", line.strip())
        if match and match[1] in names:
            result[names[match[1]]] = int(match[2])
    return result


def process_sample(adb, package):
    if package not in PACKAGES:
        raise ValueError("Only Hail's release/debug main process may be sampled")
    started = time.monotonic()
    result = {"capturedUtc": utc_now(), "hostMonotonicSeconds": started}
    pids = value_of(adb.query("pidof", package))
    if not pids or not re.fullmatch(r"[1-9][0-9]*", pids):
        return {**result, "status": "UNAVAILABLE", "reason": "HAIL_MAIN_PID_MISSING_OR_AMBIGUOUS"}
    before = value_of(adb.query("cat", f"/proc/{pids}/cmdline"))
    if before is None or before.split("\x00")[0] != package:
        return {**result, "status": "UNAVAILABLE", "reason": "HAIL_PROCESS_IDENTITY_NOT_CONFIRMED"}
    stat_raw = value_of(adb.query("cat", f"/proc/{pids}/stat"))
    status_raw = value_of(adb.query("cat", f"/proc/{pids}/status"))
    memory_raw = value_of(adb.query("dumpsys", "meminfo", pids))
    after = value_of(adb.query("cat", f"/proc/{pids}/cmdline"))
    if after is None or after.split("\x00")[0] != package:
        return {**result, "status": "UNAVAILABLE", "reason": "PROCESS_CHANGED_DURING_SAMPLE"}
    result.update(status="MEASURED", pid=int(pids), scope="HAIL_MAIN_PROCESS_CAPTURE_WINDOW")
    try:
        result["cpuCounters"] = measured(proc_stat(stat_raw)) if stat_raw else unavailable("PROC_STAT_DENIED")
    except (ValueError, TypeError):
        result["cpuCounters"] = unavailable("PROC_STAT_UNPARSEABLE")
    counters = proc_status(status_raw) if status_raw else {}
    result["memoryAndScheduling"] = measured(counters) if counters else unavailable("PROC_STATUS_DENIED_OR_UNPARSEABLE")
    memory = {}
    for label, name in (("TOTAL PSS", "totalPssKb"), ("TOTAL RSS", "totalRssKb")):
        match = re.search(r"\b" + label + r":\s*([0-9]+)", memory_raw or "")
        if match:
            memory[name] = int(match[1])
    result["dumpsysMemory"] = measured(memory) if memory else unavailable("EXPLICIT_MEMINFO_TOTALS_UNAVAILABLE")
    result["sampleDurationMs"] = (time.monotonic() - started) * 1000
    return result


def cpu_window(samples, ticks_per_second):
    if len(samples) < 2 or not number(ticks_per_second) or ticks_per_second == 0:
        return unavailable("TWO_SAMPLES_AND_DEVICE_CLK_TCK_REQUIRED")
    first, last = samples[0], samples[-1]
    a, b = value_of(first.get("cpuCounters")), value_of(last.get("cpuCounters"))
    if not a or not b or first.get("pid") != last.get("pid") or a["startTicks"] != b["startTicks"]:
        return unavailable("CONTINUOUS_SAME_PROCESS_COUNTERS_REQUIRED")
    ticks = b["userTicks"] + b["systemTicks"] - a["userTicks"] - a["systemTicks"]
    seconds = last["hostMonotonicSeconds"] - first["hostMonotonicSeconds"]
    if ticks < 0 or seconds <= 0:
        return unavailable("COUNTER_OR_CLOCK_RESET")
    return measured({"cpuSeconds": ticks / ticks_per_second, "sampleWindowSeconds": seconds,
                     "oneCorePercent": 100 * ticks / ticks_per_second / seconds}, "CAPTURE_WINDOW_INCLUDES_ADB_SAMPLING_OVERHEAD")


def capture(args):
    if args.package not in PACKAGES or not 2 <= args.samples <= 60 or not 0.1 <= args.interval <= 30:
        raise ValueError("Use a Hail package, 2–60 samples, and a 0.1–30 second interval")
    if not re.fullmatch(r"[0-9a-fA-F]{40}|[0-9a-fA-F]{64}", args.candidate_commit):
        raise ValueError("A full candidate commit hash is required")
    if not args.device_label.strip():
        raise ValueError("A stable device label is required")
    candidate_sha = sha256_file(args.apk)
    adb = ReadOnlyAdb(args.adb, args.serial)
    properties = {"firmwareFingerprint": "ro.build.fingerprint", "manufacturer": "ro.product.manufacturer",
                  "model": "ro.product.model", "androidRelease": "ro.build.version.release", "sdk": "ro.build.version.sdk"}
    device = {name: adb.query("getprop", prop) for name, prop in properties.items()}
    device["bootCount"] = integer_query(adb, "settings", "get", "global", "boot_count")
    device["bootId"] = adb.query("cat", "/proc/sys/kernel/random/boot_id")
    device["uptime"] = adb.query("cat", "/proc/uptime")
    device["clockTicksPerSecond"] = integer_query(adb, "getconf", "CLK_TCK")
    device["deviceLabel"] = args.device_label
    device["adbSerialSha256"] = hashlib.sha256(args.serial.encode()).hexdigest() if args.serial else None
    package_dump = value_of(adb.query("dumpsys", "package", args.package)) or ""
    package_build = {}
    for key in ("versionCode", "versionName", "firstInstallTime", "lastUpdateTime"):
        match = re.search(r"\b" + key + r"=([^\r\n]+)", package_dump)
        if match:
            package_build[key] = match[1].split(" ")[0] if key in {"versionCode", "versionName"} else match[1].strip()
    samples = []
    print("Read-only sampling started. Perform the trial manually; Hail state is not changed by this script.", file=sys.stderr)
    for index in range(args.samples):
        if index:
            time.sleep(args.interval)
        samples.append(process_sample(adb, args.package))
    return {"schema": SCHEMA, "kind": "HAIL_READ_ONLY_CAPTURE", "createdUtc": utc_now(),
            "candidate": {"apkSha256": candidate_sha, "commit": args.candidate_commit.lower(),
                          "apkName": Path(args.apk).name, "apkInstalledIdentityVerified": False},
            "package": args.package, "installedPackage": package_build, "device": device,
            "declaredHelperProtocol": args.helper_protocol,
            "helperProtocolScope": "USER_DECLARED_COMPARE_WITH_LOG_EXPORT",
            "samples": samples, "processCpu": cpu_window(samples, value_of(device["clockTicksPerSecond"])),
            "idleWakeups": unavailable("Not collected; process context switches are not idle wakeups", "NOT_RUN"),
            "power": unavailable("No power instrumentation run", "NOT_RUN"),
            "binderTransactions": unavailable("Not collected; log call events are only instrumented events", "NOT_RUN")}


def read_log(path):
    rows, headers, problems = [], [], []
    try:
        with Path(path).open(encoding="utf-8") as stream:
            for index, line in enumerate(stream, 1):
                if not line.strip():
                    continue
                try:
                    row = json.loads(line)
                    if not isinstance(row, dict):
                        raise ValueError("Object required")
                except (ValueError, json.JSONDecodeError):
                    problems.append(f"MALFORMED_LINE:{index}")
                    continue
                if row.get("format") == "Hail decision log":
                    headers.append(row)
                    completed = row.get("completedOperations", {})
                    summaries = completed.get("records", []) if isinstance(completed, dict) else []
                    if not isinstance(summaries, list):
                        summaries = []
                        problems.append("SUMMARY_RECORDS_NOT_AN_ARRAY")
                    rows.extend(item for item in summaries if isinstance(item, dict))
                elif "operation" in row:
                    rows.append(row)
    except (OSError, UnicodeError):
        problems.append("LOG_UNREADABLE")
    unique = {json.dumps(row, sort_keys=True, separators=(",", ":")): row for row in rows}
    return {"headers": headers, "rows": list(unique.values()), "problems": problems}


def known(value):
    return value not in UNKNOWN if isinstance(value, (str, int, float, type(None))) else False


def build_id(row):
    return tuple(row.get(name) for name in ("buildCommit", "version", "build"))


def details_complete(header, rows, session):
    retention = header.get("detailRetention", {})
    writer = header.get("writerThisProcess", {})
    coverage = next((item for item in retention.get("sessions", []) if item.get("session") == session), {})
    return (header.get("recordingVerbosity") == "VERBOSE" and retention.get("truncated") is False and
            writer.get("droppedEvents") == 0 and header.get("writeErrorsThisProcess") == 0 and
            coverage.get("sequenceGaps") == 0 and coverage.get("outOfOrderEvents") == 0 and
            any(row.get("step") == "request" for row in rows))


def trial_report(trial, base):
    output = {"id": trial.get("id"), "pair": trial.get("pair"), "condition": trial.get("condition"),
              "scenario": trial.get("scenario"), "issues": []}
    if trial.get("condition") not in {"cold", "warm"} or not trial.get("pair") or not trial.get("scenario"):
        output["issues"].append("EXPLICIT_CONDITION_PAIR_AND_SCENARIO_REQUIRED")
    log = read_log(base / trial.get("log", ""))
    output["issues"].extend(log["problems"])
    if len(log["headers"]) != 1:
        output["issues"].append("ONE_EXPORT_HEADER_REQUIRED")
    header = log["headers"][0] if log["headers"] else {}
    builds = {build_id(row) for row in [*log["rows"], *log["headers"]] if all(known(value) for value in build_id(row))}
    if len(builds) > 1:
        output["issues"].append("MIXED_BUILD_LOG_REJECTED")
    rows = [row for row in log["rows"] if row.get("operation") == trial.get("operation")]
    summaries = [row for row in rows if row.get("step") == "operation_complete"]
    if len(summaries) != 1:
        output["issues"].append("ONE_EXACT_OPERATION_COMPLETION_REQUIRED")
    summary = summaries[0] if len(summaries) == 1 else {}
    identity = build_id(summary)
    if not all(known(value) for value in identity):
        output["issues"].append("OPERATION_BUILD_IDENTITY_UNAVAILABLE")
    try:
        capture_data = json.loads((base / trial.get("capture", "")).read_text(encoding="utf-8"))
        if not isinstance(capture_data, dict) or capture_data.get("kind") != "HAIL_READ_ONLY_CAPTURE":
            raise ValueError("Wrong capture type")
    except (OSError, ValueError):
        capture_data = {}
        output["issues"].append("READ_ONLY_CAPTURE_UNAVAILABLE")
    candidate = capture_data.get("candidate", {})
    if not re.fullmatch(r"[a-f0-9]{64}", str(candidate.get("apkSha256", ""))):
        output["issues"].append("CANDIDATE_APK_SHA_UNAVAILABLE")
    if not known(candidate.get("commit")) or candidate.get("commit") != summary.get("buildCommit"):
        output["issues"].append("CANDIDATE_AND_OPERATION_COMMIT_MISMATCH_OR_UNKNOWN")
    device = capture_data.get("device", {})
    device_identity = device.get("adbSerialSha256") or device.get("deviceLabel")
    if not device_identity:
        output["issues"].append("STABLE_DEVICE_IDENTITY_REQUIRED")
    firmware = value_of(device.get("firmwareFingerprint"))
    if not firmware:
        output["issues"].append("FIRMWARE_UNAVAILABLE")
    protocol = header.get("firewall", {}).get("helper", {}).get("observedProtocol")
    if not number(protocol):
        protocol = None
        output["issues"].append("OBSERVED_HELPER_PROTOCOL_UNAVAILABLE")
    declared = capture_data.get("declaredHelperProtocol")
    if declared is not None and protocol is not None and declared != protocol:
        output["issues"].append("HELPER_PROTOCOL_MISMATCH")
    capture_boot = value_of(device.get("bootCount"))
    if capture_boot is None or summary.get("bootCount") != capture_boot or header.get("bootCount") != capture_boot:
        output["issues"].append("CAPTURE_OPERATION_AND_EXPORT_BOOT_MISMATCH_OR_UNKNOWN")
    target_count = summary.get("requestedTargets")
    target_hash = trial.get("targetSetSha256")
    if not isinstance(target_count, int) or isinstance(target_count, bool) or target_count < 0:
        target_count = None
        output["issues"].append("EXACT_REQUESTED_TARGET_COUNT_UNAVAILABLE")
    if not re.fullmatch(r"[a-f0-9]{64}", str(target_hash or "")):
        output["issues"].append("DECLARED_TARGET_SET_SHA_REQUIRED")
    duration = summary.get("elapsedMs")
    if not number(duration):
        output["issues"].append("COMPLETED_OPERATION_DURATION_UNAVAILABLE")
    complete = details_complete(header, rows, summary.get("session")) and not log["problems"]
    lock = [row["lockWaitMs"] for row in rows if row.get("step") == "mutation_started" and number(row.get("lockWaitMs"))]
    queues = [row["queueWaitMs"] for row in rows if number(row.get("queueWaitMs"))]
    calls = collections.Counter(row.get("step") for row in rows if row.get("step") in CALL_STEPS)
    counts = {name: summary.get(name) for name in ("changed", "unchanged", "missing", "notInstalled", "failed", "firewallFailures", "recoveryFallbacks")}
    output.update(operation=trial.get("operation"), logBuild={"commit": identity[0], "version": identity[1], "build": identity[2]},
                  candidate=candidate, firmwareFingerprint=firmware, helperProtocol=protocol,
                  helperProtocolEvidenceScope="EXPORT_SNAPSHOT_NOT_PER_OPERATION_PROBE", bootCount=capture_boot,
                  action=summary.get("action"), source=summary.get("source"), backend=summary.get("mode"),
                  operationStatus=summary.get("status"), requestedTargets=target_count,
                  declaredTargetSetSha256=target_hash, resultCounts=counts,
                  measurements={
                      "operationDurationMs": measured(duration, "TRACE_LIFETIME_NOT_APP_UI_READY") if number(duration) else unavailable("COMPLETION_MISSING"),
                      "lockWaitMs": {**measured(sum(lock), "SUM_OF_INSTRUMENTED_MUTATION_GATE_WAITS"), "status": "MEASURED" if complete else "LOWER_BOUND", "completeDetailEvidence": complete} if lock else unavailable("NO_RETAINED_MUTATION_WAIT"),
                      "queueWaitMs": {**measured(sum(queues), "SUM_OF_EXPLICIT_OPERATION_QUEUE_WAIT_FIELDS"), "status": "MEASURED" if complete else "LOWER_BOUND", "completeDetailEvidence": complete} if queues else unavailable("NO_EXPLICIT_OPERATION_QUEUE_WAIT_FIELD"),
                      "instrumentedCallEvents": {"status": "OBSERVED_EVENTS" if complete else "LOWER_BOUND", "counts": dict(calls),
                                                 "completeDetailEvidence": complete, "allBinderTransactions": False},
                      "processCpu": capture_data.get("processCpu", unavailable("READ_ONLY_CAPTURE_MISSING")),
                      "idleWakeups": capture_data.get("idleWakeups", unavailable("No idle-wakeup measurement", "NOT_RUN")),
                      "power": capture_data.get("power", unavailable("No power measurement", "NOT_RUN"))})
    dispatched = [row.get("elapsedMs") for row in rows if row.get("step") == "launch_dispatched" and number(row.get("elapsedMs"))]
    output["measurements"]["dispatchLatencyMs"] = measured(min(dispatched), "ACTIVITY_DISPATCH_NOT_UI_READY") if dispatched else unavailable("NO_DISPATCH_EVENT")
    output["eligibleForMatchedTiming"] = not output["issues"]
    # Changed/unchanged counts must match: re-freezing an already frozen set is different work.
    output["cohortIdentity"] = {"candidateApkSha256": candidate.get("apkSha256"), "logBuildCommit": identity[0],
                                "version": identity[1], "build": identity[2], "firmwareFingerprint": firmware,
                                "observedHelperProtocolAtExport": protocol, "bootCount": capture_boot,
                                "deviceIdentity": device_identity, "backend": summary.get("mode"), "action": summary.get("action"),
                                "source": summary.get("source"), "operationStatus": summary.get("status"),
                                "requestedTargets": target_count, "declaredTargetSetSha256": target_hash,
                                "scenario": trial.get("scenario"), "resultCounts": counts}
    return output


def analyze(manifest_path):
    path = Path(manifest_path)
    manifest = json.loads(path.read_text(encoding="utf-8"))
    if manifest.get("schema") != SCHEMA or not isinstance(manifest.get("trials"), list) or len(manifest["trials"]) > 1000:
        raise ValueError("Expected schema 1 and at most 1000 trials")
    trials = [trial_report(trial, path.parent) for trial in manifest["trials"]]
    if not manifest.get("coldDefinition") or not manifest.get("warmDefinition"):
        for trial in trials:
            trial["issues"].append("EXPLICIT_COLD_AND_WARM_DEFINITIONS_REQUIRED")
            trial["eligibleForMatchedTiming"] = False
    ids = collections.Counter(trial.get("id") for trial in trials)
    for trial in trials:
        if not trial.get("id") or ids[trial["id"]] != 1:
            trial["issues"].append("UNIQUE_TRIAL_ID_REQUIRED")
            trial["eligibleForMatchedTiming"] = False
    groups = collections.defaultdict(list)
    for trial in trials:
        if trial["eligibleForMatchedTiming"]:
            groups[(json.dumps(trial["cohortIdentity"], sort_keys=True), trial["pair"])].append(trial)
    cohorts, unmatched = {}, []
    for (identity, pair_id), values in groups.items():
        cold = [trial for trial in values if trial["condition"] == "cold"]
        warm = [trial for trial in values if trial["condition"] == "warm"]
        if len(cold) != 1 or len(warm) != 1:
            unmatched.extend(trial["id"] for trial in values)
            continue
        a, b = cold[0], warm[0]
        first, second = value_of(a["measurements"]["operationDurationMs"]), value_of(b["measurements"]["operationDurationMs"])
        cohort = cohorts.setdefault(identity, {"identity": json.loads(identity), "pairs": [], "cold": [], "warm": []})
        cohort["pairs"].append({"pair": pair_id, "coldTrial": a["id"], "warmTrial": b["id"],
                                "warmMinusColdMs": second - first,
                                "percentChange": 100 * (second - first) / first if first else None})
        cohort["cold"].append(a); cohort["warm"].append(b)
    for cohort in cohorts.values():
        for condition in ("cold", "warm"):
            values = cohort.pop(condition)
            cohort[condition] = {key: distribution([value_of(trial["measurements"][key]) for trial in values])
                                 for key in ("operationDurationMs", "lockWaitMs", "queueWaitMs", "dispatchLatencyMs")}
            cohort[condition]["instrumentedCallEventCounts"] = {step: distribution([
                trial["measurements"]["instrumentedCallEvents"]["counts"].get(step, 0) for trial in values
                if trial["measurements"]["instrumentedCallEvents"]["completeDetailEvidence"]]) for step in CALL_STEPS}
        cohort["pairedDifferenceMs"] = distribution(pair["warmMinusColdMs"] for pair in cohort["pairs"])
    return {"schema": SCHEMA, "kind": "HAIL_MATCHED_PERFORMANCE_ANALYSIS", "createdUtc": utc_now(),
            "status": "MEASURED_PAIRS" if cohorts else "NOT_RUN", "coldDefinition": manifest.get("coldDefinition"),
            "warmDefinition": manifest.get("warmDefinition"), "trials": trials, "cohorts": list(cohorts.values()),
            "unmatchedEligibleTrials": unmatched, "matchedPairCount": sum(len(cohort["pairs"]) for cohort in cohorts.values()),
            "limitations": ["Cold/warm conditions and target-set hashes are declared by the operator, not inferred from timestamps.",
                            "Candidate APK hash is a local artifact hash; this script does not prove that exact APK is installed.",
                            "Operation duration is the trace lifetime. Launch observation waiting is not app UI-ready latency.",
                            "CPU samples cover the capture window including sampling overhead, not isolated per-operation CPU.",
                            "Instrumented events are not total Binder transactions; process context switches are not idle wakeups."]}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    sample = commands.add_parser("capture", help="Fixed read-only adb queries; perform actions manually")
    sample.add_argument("--adb", default="adb")
    sample.add_argument("--serial")
    sample.add_argument("--package", choices=sorted(PACKAGES), default="com.aistra.hail")
    sample.add_argument("--apk", required=True, type=Path)
    sample.add_argument("--candidate-commit", required=True)
    sample.add_argument("--helper-protocol", type=int)
    sample.add_argument("--device-label", required=True)
    sample.add_argument("--samples", type=int, default=10)
    sample.add_argument("--interval", type=float, default=1)
    sample.add_argument("--output", required=True, type=Path)
    report = commands.add_parser("analyze", help="Compare explicit matched cold/warm trials from exported JSONL")
    report.add_argument("--manifest", required=True, type=Path)
    report.add_argument("--output", required=True, type=Path)
    targets = commands.add_parser("hash-targets", help="Hash a local newline-delimited planned app-key set")
    targets.add_argument("file", type=Path)
    args = parser.parse_args(argv)
    try:
        if args.command == "hash-targets":
            keys = sorted(set(line.strip() for line in args.file.read_text(encoding="utf-8").splitlines() if line.strip()))
            print(json.dumps({"targetCount": len(keys), "targetSetSha256": hashlib.sha256(("\n".join(keys) + "\n").encode()).hexdigest()}))
            return 0
        result = capture(args) if args.command == "capture" else analyze(args.manifest)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(result, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        print(args.output)
        return 0
    except (OSError, ValueError, TypeError) as error:
        print(f"Performance evidence could not be produced: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
