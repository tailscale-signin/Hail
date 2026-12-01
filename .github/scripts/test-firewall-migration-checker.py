"""Regression fixtures for startup-crash vs test-failure admission."""
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    "migration_checker", Path(__file__).with_name("check-firewall-migration-result.py"))
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)
M = "migratesIdleLegacyHelperAfterFreshProcess"
MARK = "HAIL_MIGRATION_TEST_123"
C = checker.TEST_CLASS
CRASH = ("ActivityManager: Crash of app com.aistra.hail.debug running instrumentation\n"
         "ActivityManager: startProcessLocked processName:com.aistra.hail.debug with non-zero startSeq:80\n")
def status(code):
    return (f"INSTRUMENTATION_STATUS: class={C}\nINSTRUMENTATION_STATUS: test={M}\n"
            f"INSTRUMENTATION_STATUS_CODE: {code}\n")
def result(output="", log="", rc=124):
    return checker.classify(output, log, M, MARK, rc == 0)

class MigrationCheckerTest(unittest.TestCase):
    def test_success(self):
        self.assertEqual(0, result(status(1) + status(0) + "OK (1 test)\nINSTRUMENTATION_CODE: -1\n", rc=0))
    def test_scoped_pretest_crash(self):
        self.assertEqual(10, result(log=MARK + "\n" + CRASH))
    def test_old_crash_is_not_retryable(self):
        self.assertEqual(1, result(log=CRASH + MARK + "\n"))
    def test_missing_marker_is_not_retryable(self):
        self.assertEqual(1, result(log=CRASH))
    def test_started_test_never_replayed(self):
        self.assertEqual(1, result(status(1), MARK + "\n" + CRASH))
    def test_logcat_start_never_replayed(self):
        self.assertEqual(1, result(log=MARK + "\nTestRunner: started: " + M + "\n" + CRASH))
    def test_assertion_failure_never_replayed(self):
        self.assertEqual(1, result(status(1) + status(-2) + "\nINSTRUMENTATION_CODE: -1\n", MARK + "\n" + CRASH))
    def test_incomplete_success_is_not_pass(self):
        self.assertEqual(1, result(status(1) + status(0), rc=0))
    def test_transport_failure_is_not_pass(self):
        self.assertEqual(1, result(status(1) + status(0) + "OK (1 test)\nINSTRUMENTATION_CODE: -1\n"))
    def test_unknown_timeout_is_not_retryable(self):
        self.assertEqual(1, result(log=MARK + "\n"))

if __name__ == "__main__":
    unittest.main()
