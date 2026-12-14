import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("platform_results", Path(__file__).with_name("check-platform-results.py"))
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)


def runner(cases, code=0):
    output = []
    for name in sorted(cases):
        cls, method = name.split("#")
        output.extend((f"INSTRUMENTATION_STATUS: class={cls}",
                       f"INSTRUMENTATION_STATUS: test={method}",
                       f"INSTRUMENTATION_STATUS_CODE: {code}"))
    return "\n".join(output) + "\nINSTRUMENTATION_CODE: -1\n"


def dependencies(conditional=False):
    return {"schema": 2, "appMinSdk": 23,
            "status": "CONDITIONAL_RUNTIME_GATE_REQUIRED" if conditional else "PASS",
            "requiredRuntimeGates": [{"api": 23, "job": "verify_platform_api_23",
                "coordinate": "dev.rikka.shizuku:api:13.1.5",
                "requiredCases": sorted(checker.BASE_CASES)}] if conditional else []}


class PlatformResultTest(unittest.TestCase):
    def test_conditional_override_requires_actual_full_case_results(self):
        result = checker.check(runner(checker.BASE_CASES), 23, 0, dependencies(True))
        self.assertTrue(result["passed"])
        self.assertEqual("PASSED", result["dependencyRuntimeGates"][0]["status"])
        for cases in (set(), checker.BASE_CASES - {next(iter(checker.BASE_CASES))}):
            self.assertFalse(checker.check(runner(cases), 23, 0, dependencies(True))["passed"])

    def test_skips_duplicates_and_wrong_classes_cannot_qualify(self):
        good = runner(checker.BASE_CASES)
        for text in (runner(checker.BASE_CASES, -3), good + good,
                     good.replace("com.aistra.hail.utils.ShizukuCompatibilityTest", "unrelated.Test")):
            self.assertFalse(checker.check(text, 23, 0, dependencies(True))["passed"])

    def test_api37_does_not_claim_api23_exception_passed(self):
        result = checker.check(runner(checker.BASE_CASES | {checker.INVENTORY_CASE}), 37, 0, dependencies(True))
        self.assertTrue(result["passed"])
        self.assertEqual("REQUIRED_IN_SEPARATE_API_LANE", result["dependencyRuntimeGates"][0]["status"])

    def test_invalid_dependency_reports_fail_closed(self):
        for field, value in (("schema", 1), ("appMinSdk", 24), ("status", "FAILED"),
                             ("requiredRuntimeGates", []), ("requiredRuntimeGates", None)):
            report = dependencies(True)
            report[field] = value
            self.assertFalse(checker.check(runner(checker.BASE_CASES), 23, 0, report)["passed"])

    def test_unknown_gate_or_case_has_no_implicit_waiver(self):
        for field, value in (("api", 24), ("job", "optional"), ("requiredCases", ["unknown#case"]),
                             ("requiredCases", [])):
            report = dependencies(True)
            report["requiredRuntimeGates"][0][field] = value
            self.assertFalse(checker.check(runner(checker.BASE_CASES), 23, 0, report)["passed"])

    def test_normal_metadata_still_requires_successful_runner(self):
        self.assertTrue(checker.check(runner(checker.BASE_CASES), 23, 0, dependencies())["passed"])
        self.assertFalse(checker.check(runner(checker.BASE_CASES), 23, 124, dependencies())["passed"])
        self.assertFalse(checker.check(runner(checker.BASE_CASES), 24, 0, dependencies())["passed"])


if __name__ == "__main__":
    unittest.main()
