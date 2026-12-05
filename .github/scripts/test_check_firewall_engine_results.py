"""Guard against green release evidence from skipped, missing, or repeated tests."""
import contextlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("engine_checker", Path(__file__).with_name("check-firewall-engine-results.py"))
CHECKER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECKER)


class FirewallEngineResultsTest(unittest.TestCase):
    def records(self, *, altered=None, omit=None, duplicate=None, finish=True, classname=None):
        lines = []
        for name in CHECKER.EXPECTED:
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

    def verify(self, text):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log = root / "runner.txt"
            log.write_text(text)
            with contextlib.redirect_stderr(io.StringIO()):
                return CHECKER.check(log, root / "report")

    def test_complete_live_scenarios_pass(self):
        self.assertTrue(self.verify(self.records()))

    def test_skip_failure_and_assumption_failure_cannot_pass(self):
        for status in (-1, -2, -3, -4):
            with self.subTest(status=status):
                self.assertFalse(self.verify(self.records(altered={CHECKER.EXPECTED[0]: status})))

    def test_missing_or_duplicate_completion_cannot_pass(self):
        self.assertFalse(self.verify(self.records(omit=CHECKER.EXPECTED[1])))
        self.assertFalse(self.verify(self.records(duplicate=CHECKER.EXPECTED[1])))

    def test_truncated_runner_cannot_pass(self):
        self.assertFalse(self.verify(self.records(finish=False)))

    def test_same_method_names_from_another_class_cannot_pass(self):
        self.assertFalse(self.verify(self.records(classname="example.UnrelatedTest")))


if __name__ == "__main__":
    unittest.main()
