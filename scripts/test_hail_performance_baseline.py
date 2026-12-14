import importlib.util
import json
from pathlib import Path
import tempfile
import types
import unittest
from unittest import mock

spec = importlib.util.spec_from_file_location("performance", Path(__file__).with_name("hail-performance-baseline.py"))
performance = importlib.util.module_from_spec(spec)
spec.loader.exec_module(performance)

COMMIT = "a" * 40


class PerformanceBaselineTest(unittest.TestCase):
    def fixture(self, directory, name, duration=100, changed=3, commit=COMMIT, truncate=False):
        summary = {"session": "session", "seq": 4, "operation": name, "step": "operation_complete",
                   "source": "home", "action": "freeze", "mode": "shizuku_disable", "status": "SUCCESS",
                   "elapsedMs": duration, "requestedTargets": 3, "changed": changed, "unchanged": 3 - changed,
                   "failed": 0, "missing": 0, "notInstalled": 0, "firewallFailures": 0, "recoveryFallbacks": 0,
                   "buildCommit": commit, "version": "1.13.fixture", "build": 70, "bootCount": 7}
        header = {"format": "Hail decision log", "schema": 1, "buildCommit": commit,
                  "version": "1.13.fixture", "build": 70, "bootCount": 7, "recordingVerbosity": "VERBOSE",
                  "writeErrorsThisProcess": 0, "writerThisProcess": {"droppedEvents": 0},
                  "detailRetention": {"truncated": truncate,
                                      "sessions": [{"session": "session", "sequenceGaps": 0, "outOfOrderEvents": 0}]},
                  "firewall": {"helper": {"observedProtocol": 11}},
                  "completedOperations": {"records": [summary]}}
        rows = [header, {"session": "session", "seq": 1, "operation": name, "step": "request", "elapsedMs": 0},
                {"session": "session", "seq": 2, "operation": name, "step": "mutation_started", "lockWaitMs": 8},
                {"session": "session", "seq": 3, "operation": name, "step": "android_call"}, summary]
        log = directory / (name + ".jsonl")
        log.write_text("\n".join(json.dumps(row) for row in rows) + "\n")
        capture = {"kind": "HAIL_READ_ONLY_CAPTURE", "candidate": {"commit": commit, "apkSha256": "b" * 64},
                   "device": {"firmwareFingerprint": performance.measured("asus/fixture/firmware"),
                              "bootCount": performance.measured(7), "deviceLabel": "fixture-handset"},
                   "declaredHelperProtocol": 11,
                   "processCpu": performance.unavailable("PROC_STAT_DENIED"),
                   "idleWakeups": performance.unavailable("No measurement", "NOT_RUN"),
                   "power": performance.unavailable("No measurement", "NOT_RUN")}
        (directory / (name + "-capture.json")).write_text(json.dumps(capture))
        return {"id": name, "pair": "pair1", "condition": "cold", "scenario": "three-installed-thawed-apps",
                "log": log.name, "capture": name + "-capture.json", "operation": name, "targetSetSha256": "c" * 64}, rows

    def analyze(self, directory, trials):
        manifest = directory / "trials.json"
        manifest.write_text(json.dumps({"schema": 1, "coldDefinition": "First manually started process",
                                       "warmDefinition": "Same process with identical target starting state", "trials": trials}))
        return performance.analyze(manifest)

    def test_percentiles_have_a_stated_interpolation_and_do_not_turn_missing_into_zero(self):
        self.assertEqual(15, performance.percentile([10, 20], 50))
        self.assertEqual(19.5, performance.percentile([10, 20], 95))
        self.assertEqual(10, performance.percentile([10], 95))
        self.assertIsNone(performance.percentile([], 95))
        self.assertEqual(0, performance.distribution([None, False, float("nan")])["n"])

    def test_matched_trials_deduplicate_header_summary_and_preserve_missing_cpu(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            cold, _ = self.fixture(directory, "cold", duration=200)
            warm, _ = self.fixture(directory, "warm", duration=100)
            warm["condition"] = "warm"
            report = self.analyze(directory, [cold, warm])
            self.assertEqual("MEASURED_PAIRS", report["status"])
            self.assertEqual(1, report["matchedPairCount"])
            self.assertEqual(-100, report["cohorts"][0]["pairs"][0]["warmMinusColdMs"])
            self.assertEqual(1, report["cohorts"][0]["cold"]["operationDurationMs"]["n"])
            metrics = report["trials"][0]["measurements"]
            self.assertEqual("UNAVAILABLE", metrics["processCpu"]["status"])
            self.assertEqual("NOT_RUN", metrics["idleWakeups"]["status"])
            self.assertFalse(metrics["instrumentedCallEvents"]["allBinderTransactions"])

    def test_changed_and_already_frozen_trials_are_not_the_same_workload(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            cold, _ = self.fixture(directory, "cold", changed=3)
            warm, _ = self.fixture(directory, "warm", changed=0)
            warm["condition"] = "warm"
            report = self.analyze(directory, [cold, warm])
            self.assertEqual(0, report["matchedPairCount"])
            self.assertEqual({"cold", "warm"}, set(report["unmatchedEligibleTrials"]))

    def test_mixed_build_history_is_rejected_even_with_a_valid_selected_operation(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            trial, rows = self.fixture(directory, "cold")
            older = dict(rows[-1], operation="older", buildCommit="d" * 40, build=69)
            rows[0]["completedOperations"]["records"].append(older)
            (directory / trial["log"]).write_text("\n".join(json.dumps(row) for row in rows))
            report = self.analyze(directory, [trial])
            self.assertIn("MIXED_BUILD_LOG_REJECTED", report["trials"][0]["issues"])
            self.assertFalse(report["trials"][0]["eligibleForMatchedTiming"])

    def test_truncated_json_and_missing_completion_never_claim_a_timing(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            trial, rows = self.fixture(directory, "cold")
            rows[0]["completedOperations"]["records"] = []
            (directory / trial["log"]).write_text("\n".join(json.dumps(row) for row in rows[:-1]) + '\n{"step":')
            report = self.analyze(directory, [trial])
            current = report["trials"][0]
            self.assertEqual("NOT_RUN", report["status"])
            self.assertEqual("UNAVAILABLE", current["measurements"]["operationDurationMs"]["status"])
            self.assertTrue(any(issue.startswith("MALFORMED_LINE") for issue in current["issues"]))

    def test_unreadable_log_returns_an_evidence_failure_not_a_successful_empty_run(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            trial, _ = self.fixture(directory, "cold")
            (directory / trial["log"]).unlink()
            report = self.analyze(directory, [trial])
            self.assertEqual("NOT_RUN", report["status"])
            self.assertIn("LOG_UNREADABLE", report["trials"][0]["issues"])

    def test_retained_completion_keeps_latency_but_rotated_details_cannot_prove_call_or_wait_totals(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            trial, _ = self.fixture(directory, "cold", truncate=True)
            report = self.analyze(directory, [trial])
            measurements = report["trials"][0]["measurements"]
            self.assertEqual("MEASURED", measurements["operationDurationMs"]["status"])
            self.assertEqual("LOWER_BOUND", measurements["instrumentedCallEvents"]["status"])
            self.assertEqual("LOWER_BOUND", measurements["lockWaitMs"]["status"])
            self.assertIsNone(performance.value_of(measurements["lockWaitMs"]))

    def test_candidate_commit_protocol_and_boot_must_match_the_operation_evidence(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            trial, _ = self.fixture(directory, "cold")
            capture_path = directory / trial["capture"]
            capture = json.loads(capture_path.read_text())
            capture["candidate"]["commit"] = "e" * 40
            capture["declaredHelperProtocol"] = 12
            capture["device"]["bootCount"] = performance.measured(8)
            capture_path.write_text(json.dumps(capture))
            issues = self.analyze(directory, [trial])["trials"][0]["issues"]
            self.assertIn("CANDIDATE_AND_OPERATION_COMMIT_MISMATCH_OR_UNKNOWN", issues)
            self.assertIn("HELPER_PROTOCOL_MISMATCH", issues)
            self.assertIn("CAPTURE_OPERATION_AND_EXPORT_BOOT_MISMATCH_OR_UNKNOWN", issues)

    def test_read_only_allowlist_rejects_mutations_and_shell_injection_before_adb(self):
        adb = performance.ReadOnlyAdb()
        with mock.patch.object(performance.subprocess, "run") as run:
            for command in (("am", "force-stop", "com.aistra.hail"), ("dumpsys", "batterystats", "--reset"),
                            ("cmd", "appops", "set", "com.aistra.hail", "RUN_IN_BACKGROUND", "allow"),
                            ("cat", "/proc/1/stat; id"), ("pidof", "other.app")):
                with self.assertRaises(ValueError):
                    adb.query(*command)
            run.assert_not_called()
            run.return_value = types.SimpleNamespace(returncode=0, stdout="fingerprint", stderr="")
            self.assertEqual("fingerprint", performance.value_of(adb.query("getprop", "ro.build.fingerprint")))
            self.assertEqual(["adb", "shell", "getprop", "ro.build.fingerprint"], run.call_args.args[0])

    def test_pid_reuse_and_missing_counters_cannot_produce_cpu_usage(self):
        first = {"pid": 10, "hostMonotonicSeconds": 1,
                 "cpuCounters": performance.measured({"startTicks": 100, "userTicks": 10, "systemTicks": 5})}
        last = {"pid": 10, "hostMonotonicSeconds": 2,
                "cpuCounters": performance.measured({"startTicks": 101, "userTicks": 40, "systemTicks": 5})}
        self.assertEqual("UNAVAILABLE", performance.cpu_window([first, last], 100)["status"])
        last["cpuCounters"]["value"]["startTicks"] = 100
        self.assertEqual(0.3, performance.cpu_window([first, last], 100)["value"]["cpuSeconds"])
        self.assertEqual("UNAVAILABLE", performance.cpu_window([first, last], None)["status"])

    def test_process_stat_parsing_handles_spaces_and_context_switches_are_not_wakeups(self):
        fields = ["S"] + ["0"] * 21
        for index, value in ((11, "12"), (12, "4"), (19, "200"), (20, "4096"), (21, "8")):
            fields[index] = value
        parsed = performance.proc_stat("100 (Hail (main) process) " + " ".join(fields))
        self.assertEqual(12, parsed["userTicks"])
        counters = performance.proc_status("VmRSS:\t2048 kB\nvoluntary_ctxt_switches:\t35\nnonvoluntary_ctxt_switches:\t2")
        self.assertEqual(35, counters["voluntaryContextSwitches"])
        self.assertNotIn("idleWakeups", counters)


if __name__ == "__main__":
    unittest.main()
