"""Offline proof/identity gate tests. No key is opened and no signature is made."""
import copy
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

import prepare_signatures as prep


class PreparationGateTest(unittest.TestCase):
    def setUp(self):
        self.pins = prep.Pins("a" * 40, 123, 2, 456, "b" * 64, "c" * 64)
        jobs = [
            {"name": name, "status": "completed", "conclusion": "success",
             "run_id": 123, "head_sha": "a" * 40, "run_attempt": 2}
            for name in sorted(prep.REQUIRED_JOBS)
        ]
        jobs.append({"name": "publish", "status": "completed", "conclusion": "skipped",
                     "run_id": 123, "head_sha": "a" * 40, "run_attempt": 2})
        self.proof = {
            "main": {"ref": "refs/heads/main", "object": {"type": "commit", "sha": "a" * 40}},
            "run": {"id": 123, "head_sha": "a" * 40, "head_branch": "main", "event": "push",
                    "path": ".github/workflows/android.yml", "run_attempt": 2,
                    "status": "completed", "conclusion": "success", "repository": {"full_name": prep.REPO}},
            "jobs": {"total_count": len(jobs), "jobs": jobs},
            "artifact": {"id": 456, "name": "Hail-unsigned-release", "expired": False,
                         "digest": "sha256:" + "b" * 64,
                         "workflow_run": {"id": 123, "head_sha": "a" * 40, "head_branch": "main"}},
        }

    def refuses(self, document):
        with self.assertRaises(prep.PreparationError):
            prep.validate_api_proof(self.pins, document)

    def test_accepts_complete_exact_main_offline_route_proof(self):
        prep.validate_api_proof(self.pins, self.proof)

    def test_rejects_main_moved_or_wrong_ref(self):
        for field, value in (("sha", "d" * 40), ("type", "tag")):
            with self.subTest(field=field):
                proof = copy.deepcopy(self.proof)
                proof["main"]["object"][field] = value
                self.refuses(proof)

    def test_rejects_pr_wrong_attempt_failed_or_unfinished_run(self):
        for field, value in (("event", "pull_request"), ("run_attempt", 1),
                             ("conclusion", "failure"), ("status", "in_progress"),
                             ("path", ".github/workflows/other.yml")):
            with self.subTest(field=field):
                proof = copy.deepcopy(self.proof)
                proof["run"][field] = value
                self.refuses(proof)

    def test_rejects_incomplete_failed_duplicate_or_wrong_attempt_gate(self):
        for change in ("missing", "failure", "duplicate", "wrong_attempt", "missing_attempt"):
            with self.subTest(change=change):
                proof = copy.deepcopy(self.proof)
                jobs = proof["jobs"]["jobs"]
                if change == "missing":
                    jobs.pop(0)
                    proof["jobs"]["total_count"] = len(jobs)
                elif change == "failure":
                    jobs[0]["conclusion"] = "failure"
                elif change == "duplicate":
                    jobs.append(copy.deepcopy(jobs[0]))
                    proof["jobs"]["total_count"] = len(jobs)
                elif change == "wrong_attempt":
                    jobs[0]["run_attempt"] = 1
                else:
                    jobs[0].pop("run_attempt")
                self.refuses(proof)

    def test_rejects_truncated_jobs_and_non_skipped_repository_publisher(self):
        proof = copy.deepcopy(self.proof)
        proof["jobs"]["total_count"] += 1
        self.refuses(proof)
        proof = copy.deepcopy(self.proof)
        proof["jobs"]["jobs"][-1]["conclusion"] = "success"
        self.refuses(proof)

    def test_rejects_expired_replaced_or_other_run_artifact(self):
        for field, value in (("expired", True), ("id", 999), ("digest", "sha256:" + "d" * 64)):
            with self.subTest(field=field):
                proof = copy.deepcopy(self.proof)
                proof["artifact"][field] = value
                self.refuses(proof)
        proof = copy.deepcopy(self.proof)
        proof["artifact"]["workflow_run"]["id"] = 999
        self.refuses(proof)

    def test_proof_capture_requires_recent_explicit_utc(self):
        now = datetime(2026, 12, 12, 1, 0, tzinfo=timezone.utc)
        self.assertEqual(prep.captured_time(now.isoformat(), now), now)
        for value in ((now - timedelta(minutes=16)).isoformat(),
                      (now + timedelta(minutes=1)).isoformat(), "2026-12-12T01:00:00"):
            with self.subTest(value=value), self.assertRaises(prep.PreparationError):
                prep.captured_time(value, now)

    def test_unresolved_pins_refuse_before_proof_or_key_access(self):
        argv = ["prepare_signatures.py", "--apk", "unread.apk", "--artifact-zip", "unread.zip",
                "--proof-dir", "unread-proof", "--keystore", "unread.p12", "--previous-apk", "unread-previous.apk",
                "--build-tools", "unread-tools", "--output-dir", "uncreated-output",
                "--source-sha", "UNRESOLVED_SOURCE_SHA", "--run", "123", "--attempt", "2",
                "--artifact", "456", "--artifact-sha256", "b" * 64, "--unsigned-sha256", "c" * 64,
                "--proof-captured-at", datetime.now(timezone.utc).isoformat(), "--password-env", "UNREAD_PASSWORD"]
        with (mock.patch("sys.argv", argv), mock.patch.object(prep, "load_proof") as proof,
              mock.patch.object(prep, "load_existing_identity") as key):
            with self.assertRaises(prep.PreparationError):
                prep.main()
            proof.assert_not_called()
            key.assert_not_called()

    def test_wrong_unsigned_digest_refuses_without_parsing_apk(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            archive = root / "artifact.zip"
            archive.write_bytes(b"invalid archive")
            pins = prep.Pins("a" * 40, 123, 2, 456, prep.digest(archive.read_bytes()), "c" * 64)
            apk = root / "candidate.apk"
            apk.write_bytes(b"unapproved bytes")
            with self.assertRaisesRegex(prep.PreparationError, "Unsigned APK digest mismatch"):
                prep.verified_unsigned(archive, apk, pins)


if __name__ == "__main__":
    unittest.main()
