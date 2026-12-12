"""Guard against green release evidence from skipped, missing, or repeated tests."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("engine_checker", Path(__file__).with_name("check-firewall-engine-results.py"))
CHECKER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECKER)


class FirewallEngineResultsTest(unittest.TestCase):
    def records(self, *, altered=None, omit=None, duplicate=None, finish=True, classname=None, names=None):
        lines = []
        for name in CHECKER.EXPECTED if names is None else names:
            if name == omit:
                continue
            for code in (1, (altered or {}).get(name, 0)):
                lines += [f"INSTRUMENTATION_STATUS: class={classname or CHECKER.CLASS}",
                          f"INSTRUMENTATION_STATUS: test={name}", f"INSTRUMENTATION_STATUS_CODE: {code}"]
            if name == duplicate:
                lines += [f"INSTRUMENTATION_STATUS: class={CHECKER.CLASS}",
                          f"INSTRUMENTATION_STATUS: test={name}", "INSTRUMENTATION_STATUS_CODE: 0"]
        if finish:
            lines.append("INSTRUMENTATION_CODE: -1")
        return "\n".join(lines)

    def verify(self, text, suite="ci"):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log = root / "runner.txt"
            log.write_text(text)
            with contextlib.redirect_stderr(io.StringIO()):
                return CHECKER.check(log, root / "report", suite)

    def test_complete_live_scenarios_pass(self):
        self.assertTrue(self.verify(self.records()))

    def test_skip_failure_and_assumption_failure_cannot_pass(self):
        for status in (-1, -2, -3, -4):
            with self.subTest(status=status):
                self.assertFalse(self.verify(self.records(altered={CHECKER.EXPECTED[0]: status})))

    def test_missing_or_duplicate_completion_cannot_pass(self):
        self.assertFalse(self.verify(self.records(omit=CHECKER.EXPECTED[1])))
        self.assertFalse(self.verify(self.records(duplicate=CHECKER.EXPECTED[1])))

    def test_absence_and_unavailable_requests_are_independently_required(self):
        required = (
            "partialActivationPreservesSelectionAndPendingRequests",
            "confirmedAbsentTargetIsSkippedWithoutClaimingProtectionOrLosingSelection",
            "confirmedAbsentSelectionCannotReportProtectionWithoutInstalledTargets",
        )
        for name in required:
            with self.subTest(name=name):
                self.assertIn(name, CHECKER.EXPECTED)
                self.assertIn(name, CHECKER.PHYSICAL_EXPECTED)
                self.assertFalse(self.verify(self.records(omit=name)))
                self.assertFalse(self.verify(self.records(altered={name: -3})))
                self.assertFalse(self.verify(self.records(names=CHECKER.PHYSICAL_EXPECTED, omit=name), "physical-device"))

    def test_truncated_runner_cannot_pass(self):
        self.assertFalse(self.verify(self.records(finish=False)))

    def test_same_method_names_from_another_class_cannot_pass(self):
        self.assertFalse(self.verify(self.records(classname="example.UnrelatedTest")))

    def test_physical_subset_cannot_pass_default_ci_gate(self):
        physical = self.records(omit=CHECKER.CI_ONLY)
        self.assertFalse(self.verify(physical))
        self.assertTrue(self.verify(physical, "physical-device"))
        self.assertEqual(11, len(CHECKER.EXPECTED))
        self.assertEqual(10, len(CHECKER.PHYSICAL_EXPECTED))

    def test_physical_profile_still_requires_every_completion_once(self):
        required = CHECKER.PHYSICAL_EXPECTED[-1]
        self.assertFalse(self.verify(self.records(names=CHECKER.PHYSICAL_EXPECTED, omit=required), "physical-device"))
        self.assertFalse(self.verify(self.records(names=CHECKER.PHYSICAL_EXPECTED, duplicate=required), "physical-device"))
        self.assertFalse(self.verify(self.records(names=CHECKER.PHYSICAL_EXPECTED, altered={required: -3}), "physical-device"))

    def test_physical_profile_rejects_a_ci_only_case(self):
        self.assertFalse(self.verify(self.records(), "physical-device"))
        started = self.records(omit=CHECKER.CI_ONLY, finish=False) + "\n" + "\n".join((
            f"INSTRUMENTATION_STATUS: class={CHECKER.CLASS}",
            f"INSTRUMENTATION_STATUS: test={CHECKER.CI_ONLY}",
            "INSTRUMENTATION_STATUS_CODE: 1", "INSTRUMENTATION_CODE: -1"))
        self.assertFalse(self.verify(started, "physical-device"))

    def test_physical_evidence_names_the_unperformed_case(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log = root / "runner.txt"
            log.write_text(self.records(omit=CHECKER.CI_ONLY))
            self.assertTrue(CHECKER.check(log, root / "report", "physical-device"))
            evidence = json.loads((root / "report/engine-results.json").read_text())
            self.assertEqual("physical-device", evidence["suite"])
            self.assertEqual(10, len(evidence["cases"]))
            self.assertEqual([{"class": CHECKER.CLASS, "method": CHECKER.CI_ONLY,
                              "reason": CHECKER.CI_ONLY_REASON}], evidence["notRunCases"])
            self.assertFalse(evidence["physicalNetworkTrafficValidated"])
            self.assertFalse(evidence["shizukuServerDeathValidated"])


if __name__ == "__main__":
    unittest.main()
