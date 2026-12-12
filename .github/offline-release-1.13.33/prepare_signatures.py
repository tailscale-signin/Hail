#!/usr/bin/env python3
"""Prepare public Hail signatures locally from a verified exact-main artifact.

No network or publication operations are performed. The existing private key is
loaded only after artifact, recent API proof and prior-public-signer checks pass.
Only detached-signatures.json and preparation-metadata.json survive the process.
"""
from __future__ import annotations

import argparse
import base64
import getpass
import hashlib
import io
import json
import os
import re
import runpy
import subprocess
import sys
import tempfile
import zipfile
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from types import SimpleNamespace

REPO = "tailscale-signin/Hail"
VERSION = "1.13.33"
VERSION_CODE = 70
APK_NAME = "Hail-v1.13.33.apk"
SIGNER = "7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e"
PREVIOUS_VERSION = "1.13.32"
PREVIOUS_CODE = 69
PREVIOUS_SHA = "4a330b0379dc63f96b3e882a4dbbb558143f3096a180a360c352f4cdf92ce67d"
MAX_PROOF_AGE_SECONDS = 15 * 60
REQUIRED_JOBS = {
    "build_candidate", "verify", "verify_firewall_migration",
    "verify_shortcut_controls", "verify_shortcut_icon_api_29",
    "verify_shortcut_icon_api_30", "verify_shortcuts", "verify_nova",
    "release_readiness",
}


class PreparationError(Exception):
    """A safe, fixed diagnostic suitable for output without secret data."""


def require(condition: bool, message: str) -> None:
    if not condition:
        raise PreparationError(message)


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


@dataclass(frozen=True)
class Pins:
    source_sha: str
    run: int
    attempt: int
    artifact: int
    archive_sha256: str
    unsigned_sha256: str

    def validate(self) -> None:
        require(bool(re.fullmatch(r"[0-9a-f]{40}", self.source_sha)),
                "Source SHA must be an explicit lowercase 40-character pin.")
        require(all(value > 0 for value in (self.run, self.attempt, self.artifact)),
                "Run, attempt and artifact IDs must be positive pins.")
        for value in (self.archive_sha256, self.unsigned_sha256):
            require(bool(re.fullmatch(r"[0-9a-f]{64}", value)),
                    "APK and archive SHA-256 values must be explicit lowercase pins.")


def captured_time(value: str, now: datetime | None = None) -> datetime:
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        raise PreparationError("Proof capture timestamp must be ISO-8601 UTC.") from None
    require(parsed.tzinfo is not None and parsed.utcoffset().total_seconds() == 0,
            "Proof capture timestamp must explicitly use UTC.")
    age = ((now or datetime.now(timezone.utc)) - parsed).total_seconds()
    require(-30 <= age <= MAX_PROOF_AGE_SECONDS,
            "API proof is stale or from the future; capture fresh proof before signing.")
    return parsed


def job_rows(document: object) -> list[dict]:
    pages = document if isinstance(document, list) else [document]
    require(bool(pages) and all(isinstance(page, dict) for page in pages),
            "Jobs proof must contain raw GitHub jobs response pages.")
    rows = []
    totals = set()
    for page in pages:
        require(isinstance(page.get("jobs"), list) and isinstance(page.get("total_count"), int),
                "Jobs proof is incomplete.")
        totals.add(page["total_count"])
        rows.extend(page["jobs"])
    require(len(totals) == 1 and len(rows) == next(iter(totals)) and
            all(isinstance(row, dict) for row in rows),
            "Jobs proof is truncated or has inconsistent pagination.")
    return rows


def validate_api_proof(pins: Pins, documents: dict[str, object]) -> None:
    pins.validate()
    main, run, artifact = (documents[name] for name in ("main", "run", "artifact"))
    require(all(isinstance(value, dict) for value in (main, run, artifact)),
            "Main, run and artifact proof must be raw GitHub JSON objects.")
    require(main.get("ref") == "refs/heads/main" and
            main.get("object", {}).get("type") == "commit" and
            main.get("object", {}).get("sha") == pins.source_sha,
            "Current-main proof differs from the pinned source commit.")
    require(run.get("id") == pins.run and run.get("head_sha") == pins.source_sha and
            run.get("head_branch") == "main" and run.get("event") == "push" and
            run.get("path") == ".github/workflows/android.yml" and
            run.get("run_attempt") == pins.attempt and
            run.get("status") == "completed" and run.get("conclusion") == "success" and
            run.get("repository", {}).get("full_name") == REPO,
            "Run proof is not the successful pinned exact-main CI attempt.")
    rows = job_rows(documents["jobs"])
    for name in REQUIRED_JOBS | {"publish"}:
        matches = [row for row in rows if row.get("name") == name]
        conclusion = "skipped" if name == "publish" else "success"
        require(len(matches) == 1 and matches[0].get("status") == "completed" and
                matches[0].get("conclusion") == conclusion and
                matches[0].get("run_id") == pins.run and
                matches[0].get("head_sha") == pins.source_sha and
                matches[0].get("run_attempt") == pins.attempt,
                "A required exact-main CI gate or the offline publication route is unverified.")
    require(artifact.get("id") == pins.artifact and
            artifact.get("name") == "Hail-unsigned-release" and
            artifact.get("expired") is False and
            artifact.get("digest") == "sha256:" + pins.archive_sha256 and
            artifact.get("workflow_run", {}).get("id") == pins.run and
            artifact.get("workflow_run", {}).get("head_sha") == pins.source_sha and
            artifact.get("workflow_run", {}).get("head_branch") == "main",
            "Artifact proof differs from the pinned exact-main release artifact.")


def read_bounded(path: Path, limit: int, description: str) -> bytes:
    require(path.is_file() and path.stat().st_size <= limit,
            description + " is missing or exceeds the allowed size.")
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    require(len(data) <= limit, description + " exceeds the allowed size.")
    return data


def load_proof(directory: Path) -> tuple[dict[str, object], dict[str, str]]:
    documents, hashes = {}, {}
    for name in ("main", "run", "jobs", "artifact"):
        data = read_bounded(directory / (name + ".json"), 8 * 1024 * 1024, "API proof")
        try:
            documents[name] = json.loads(data)
        except (UnicodeError, ValueError):
            raise PreparationError("API proof contains invalid JSON.") from None
        hashes[name + ".json"] = digest(data)
    return documents, hashes


def verified_unsigned(archive: Path, apk: Path, pins: Pins) -> bytes:
    archive_bytes = read_bounded(archive, 300 * 1024 * 1024, "Artifact archive")
    require(digest(archive_bytes) == pins.archive_sha256, "Artifact ZIP digest mismatch.")
    unsigned = read_bounded(apk, 256 * 1024 * 1024, "Unsigned APK")
    require(digest(unsigned) == pins.unsigned_sha256, "Unsigned APK digest mismatch.")
    try:
        with zipfile.ZipFile(io.BytesIO(archive_bytes)) as bundle:
            entries = bundle.infolist()
            require(len(entries) == 3 and {e.filename for e in entries} ==
                    {APK_NAME, "SHA256SUMS", "output-metadata.json"} and
                    all(not e.is_dir() and e.file_size <= 256 * 1024 * 1024 for e in entries),
                    "Artifact archive contents differ from the expected release bundle.")
            require(bundle.read(APK_NAME) == unsigned,
                    "Supplied unsigned APK differs from the pinned artifact payload.")
            metadata = json.loads(bundle.read("output-metadata.json"))
            elements = metadata.get("elements", [])
            require(metadata.get("applicationId") == "com.aistra.hail" and len(elements) == 1 and
                    elements[0].get("versionName") == VERSION and
                    elements[0].get("versionCode") == VERSION_CODE and
                    elements[0].get("outputFile") == APK_NAME,
                    "Artifact package or version metadata differs from Hail v1.13.33 (70).")
            sums = bundle.read("SHA256SUMS").decode("ascii").splitlines()
            require(len(sums) == 1 and bool(re.fullmatch(
                re.escape(pins.unsigned_sha256) + r"\s+\*?" + re.escape(APK_NAME), sums[0])),
                "Artifact APK checksum does not match its SHA256SUMS file.")
    except (zipfile.BadZipFile, KeyError, UnicodeError, ValueError):
        raise PreparationError("Artifact archive or its metadata is invalid.") from None
    return unsigned


def public_command(arguments: list[str], env: dict[str, str], description: str) -> str:
    try:
        completed = subprocess.run(arguments, capture_output=True, timeout=60, env=env, check=False)
    except (OSError, subprocess.TimeoutExpired):
        raise PreparationError(description + " could not complete.") from None
    require(completed.returncode == 0, description + " failed.")
    return completed.stdout.decode("utf-8", errors="replace")


def verify_identity_and_alignment(apk: Path, build_tools: Path, env: dict[str, str], version: str, code: int) -> None:
    public_command([str(build_tools / "zipalign"), "-c", "-P", "16", "4", str(apk)], env,
                   "Official APK alignment verification")
    badging = public_command([str(build_tools / "aapt2"), "dump", "badging", str(apk)], env,
                             "Official APK identity verification")
    line = badging.splitlines()[0] if badging.splitlines() else ""
    values = dict(re.findall(r"(\w+)='([^']*)'", line))
    require(line.startswith("package:") and values.get("name") == "com.aistra.hail" and
            values.get("versionName") == version and values.get("versionCode") == str(code),
            "APK package identity or version does not match the pinned release.")


def verify_android(apk: Path, build_tools: Path, env: dict[str, str], version: str, code: int) -> None:
    report = public_command([str(build_tools / "apksigner"), "verify", "--verbose", "--print-certs",
                             str(apk)], env, "Official APK signature verification")
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$",
                              report, flags=re.MULTILINE)
    require(len(fingerprints) == 1 and fingerprints[0].lower() == SIGNER,
            "APK signer differs from the existing Hail fork certificate.")
    lines = {line.strip() for line in report.splitlines()}
    require("Verified using v1 scheme (JAR signing): true" in lines and
            "Verified using v2 scheme (APK Signature Scheme v2): true" in lines,
            "APK must verify using both v1 and v2 signing schemes.")
    verify_identity_and_alignment(apk, build_tools, env, version, code)


def password_input(arguments: argparse.Namespace) -> bytes:
    if arguments.password_env:
        value = os.environ.pop(arguments.password_env, None)
        require(value is not None, "Password environment input is unavailable.")
        password = value.encode("utf-8")
    elif arguments.password_fd is not None:
        require(arguments.password_fd >= 3, "Password input must use a private inherited file descriptor.")
        with os.fdopen(os.dup(arguments.password_fd), "rb") as stream:
            password = stream.read(4097)
        if password.endswith(b"\n"):
            password = password[:-1]
            if password.endswith(b"\r"):
                password = password[:-1]
    else:
        require(sys.stdin.isatty(), "Secure password prompt requires an interactive terminal.")
        password = getpass.getpass("Existing Hail keystore password: ").encode("utf-8")
    require(0 < len(password) <= 4096, "Password input is missing or too long.")
    return password


def load_existing_identity(arguments: argparse.Namespace):
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.hazmat.primitives.serialization import pkcs12

    password = password_input(arguments)
    encoded = read_bounded(arguments.keystore, 1024 * 1024, "Existing Hail keystore")
    try:
        key, certificate, _ = pkcs12.load_key_and_certificates(encoded, password)
    except Exception:
        raise PreparationError("Existing Hail keystore could not be unlocked.") from None
    finally:
        del password, encoded
    require(isinstance(key, rsa.RSAPrivateKey) and key.key_size == 4096 and certificate is not None,
            "Existing keystore does not contain the expected Hail RSA signing identity.")
    require(certificate.fingerprint(hashes.SHA256()).hex() == SIGNER and
            key.public_key().public_numbers() == certificate.public_key().public_numbers(),
            "Existing keystore identity differs from the pinned Hail certificate.")
    return key, certificate, certificate.public_bytes(serialization.Encoding.DER)


def assemble_public(reconstructor, unsigned: bytes, cms: bytes, signature: bytes, certificate_der: bytes) -> bytes:
    """Exact v2 envelope used by the unchanged established reconstructor."""
    require(len(signature) == 512, "Unexpected RSA v2 signature length.")
    lp, u32, u64 = reconstructor.lp, reconstructor.u32, reconstructor.u64
    v1 = reconstructor.add_v1(unsigned, cms)
    algorithm = u32(0x0103)
    signed_data = lp(lp(algorithm + lp(reconstructor.v2_digest(v1)))) + lp(lp(certificate_der)) + lp(b"")
    from cryptography import x509
    from cryptography.hazmat.primitives import serialization
    certificate = x509.load_der_x509_certificate(certificate_der)
    public_key = certificate.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    signer = lp(signed_data) + lp(lp(algorithm + lp(signature))) + lp(public_key)
    value = lp(lp(signer))
    pair = u64(4 + len(value)) + u32(reconstructor.V2_ID) + value
    padding_length = (-(8 + len(pair) + 8 + 16)) % 4096
    if padding_length and padding_length < 12:
        padding_length += 4096
    if padding_length:
        pair += u64(padding_length - 8) + u32(0x42726577) + b"\x00" * (padding_length - 12)
    size = len(pair) + 24
    return reconstructor.add_v2(v1, u64(size) + pair + u64(size) + reconstructor.MAGIC)


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(description=__doc__)
    for name in ("apk", "artifact-zip", "proof-dir", "keystore", "previous-apk", "build-tools", "output-dir"):
        result.add_argument("--" + name, type=Path, required=True)
    result.add_argument("--source-sha", required=True)
    result.add_argument("--run", type=int, required=True)
    result.add_argument("--attempt", type=int, required=True)
    result.add_argument("--artifact", type=int, required=True)
    result.add_argument("--artifact-sha256", required=True)
    result.add_argument("--unsigned-sha256", required=True)
    result.add_argument("--proof-captured-at", required=True,
                        help="UTC timestamp when root freshly collected the four raw API proof files")
    secret = result.add_mutually_exclusive_group(required=True)
    secret.add_argument("--password-env", metavar="VARIABLE_NAME", help="Environment variable name, never its value")
    secret.add_argument("--password-fd", type=int, metavar="FD", help="Private inherited FD containing the password")
    secret.add_argument("--password-prompt", action="store_true", help="Use an interactive protected prompt")
    return result


def main() -> None:
    arguments = parser().parse_args()
    require(not sys.flags.optimize, "Run without Python optimization so established verification checks remain active.")
    os.umask(0o077)
    pins = Pins(arguments.source_sha, arguments.run, arguments.attempt, arguments.artifact,
                arguments.artifact_sha256, arguments.unsigned_sha256)
    pins.validate()
    captured_time(arguments.proof_captured_at)
    require(not arguments.output_dir.exists(), "Output directory already exists; no files will be replaced.")
    documents, proof_hashes = load_proof(arguments.proof_dir)
    validate_api_proof(pins, documents)
    unsigned = verified_unsigned(arguments.artifact_zip, arguments.apk, pins)
    previous = read_bounded(arguments.previous_apk, 256 * 1024 * 1024, "Previous public APK")
    require(digest(previous) == PREVIOUS_SHA, "Previous public Hail v1.13.32 APK digest mismatch.")
    verifier_env = dict(os.environ)
    if arguments.password_env:
        verifier_env.pop(arguments.password_env, None)
    verifier_env["PYTHONOPTIMIZE"] = "0"
    for program in ("apksigner", "zipalign", "aapt2"):
        require((arguments.build_tools / program).is_file() and
                os.access(arguments.build_tools / program, os.X_OK),
                "Required official Android verifier is unavailable.")
    with tempfile.TemporaryDirectory(prefix="hail-public-signature-check-") as temp:
        # Verify the same captured public APK bytes, avoiding a path replacement race.
        previous_copy = Path(temp) / "Hail-v1.13.32.apk"
        previous_copy.write_bytes(previous)
        verify_android(previous_copy, arguments.build_tools, verifier_env, PREVIOUS_VERSION, PREVIOUS_CODE)
        unsigned_copy = Path(temp) / "verified-unsigned.apk"
        unsigned_copy.write_bytes(unsigned)
        verify_identity_and_alignment(unsigned_copy, arguments.build_tools, verifier_env, VERSION, VERSION_CODE)
        reconstructor = SimpleNamespace(**runpy.run_path(str(Path(__file__).with_name("reconstruct_signed_apk.py"))))
        original, _, _, _ = reconstructor.split_zip(unsigned)
        require(not original.endswith(reconstructor.MAGIC), "Input APK already contains an APK signing block.")
        _, sf = reconstructor.v1_documents(unsigned)
        captured_time(arguments.proof_captured_at)
        latest_documents, latest_hashes = load_proof(arguments.proof_dir)
        require(latest_hashes == proof_hashes, "API proof changed during preparation.")
        validate_api_proof(pins, latest_documents)
        # Key/password access starts only after all preceding proof and artifact checks.
        key, certificate, certificate_der = load_existing_identity(arguments)
        # A protected interactive prompt may take time; refuse stale proof
        # again before the first signature operation.
        captured_time(arguments.proof_captured_at)
        from cryptography.hazmat.primitives import hashes, serialization
        from cryptography.hazmat.primitives.asymmetric import padding
        from cryptography.hazmat.primitives.serialization import pkcs7
        cms = pkcs7.PKCS7SignatureBuilder().set_data(sf).add_signer(certificate, key, hashes.SHA256()).sign(
            serialization.Encoding.DER,
            [pkcs7.PKCS7Options.DetachedSignature, pkcs7.PKCS7Options.Binary, pkcs7.PKCS7Options.NoAttributes])
        v1 = reconstructor.add_v1(unsigned, cms)
        signed_data = (reconstructor.lp(reconstructor.lp(reconstructor.u32(0x0103) +
                       reconstructor.lp(reconstructor.v2_digest(v1)))) +
                       reconstructor.lp(reconstructor.lp(certificate_der)) + reconstructor.lp(b""))
        signature = key.sign(signed_data, padding.PKCS1v15(), hashes.SHA256())
        del key
        signed = assemble_public(reconstructor, unsigned, cms, signature, certificate_der)
        recipe = {"unsigned_sha256": pins.unsigned_sha256, "v1_cms": base64.b64encode(cms).decode("ascii"),
                  "v2_signature": base64.b64encode(signature).decode("ascii"), "signed_sha256": digest(signed)}
        require(reconstructor.assemble(unsigned, recipe) == signed,
                "Established reconstruction differs from the prepared signed APK.")
        signed_apk = Path(temp) / APK_NAME
        signed_apk.write_bytes(signed)
        verify_android(signed_apk, arguments.build_tools, verifier_env, VERSION, VERSION_CODE)
        # The reconstructor uses OpenSSL only on public CMS/certificate data. All
        # official verification has completed before writing either public output.
        captured_time(arguments.proof_captured_at)
        final_documents, final_hashes = load_proof(arguments.proof_dir)
        require(final_hashes == proof_hashes, "API proof changed during preparation.")
        validate_api_proof(pins, final_documents)
        checksum = (recipe["signed_sha256"] + "  " + APK_NAME + "\n").encode("ascii")
        require(len(checksum) == 84, "Unexpected checksum-file length.")
        metadata = {
            "repository": REPO, "version": VERSION, "version_code": VERSION_CODE,
            "source_sha": pins.source_sha, "run": pins.run, "run_attempt": pins.attempt,
            "artifact": pins.artifact, "zip_sha256": pins.archive_sha256,
            "unsigned_sha256": pins.unsigned_sha256, "signed_sha256": recipe["signed_sha256"],
            "signed_size": len(signed), "checksum_sha256": digest(checksum),
            "signer_sha256": SIGNER, "previous_version": PREVIOUS_VERSION,
            "previous_apk_sha256": PREVIOUS_SHA, "api_proof_sha256": proof_hashes,
            "proof_captured_at": arguments.proof_captured_at,
            "verified_at": datetime.now(timezone.utc).isoformat(),
            "verified_v1": True, "verified_v2": True, "verified_alignment_page_kib": 16,
            "verified_original_payload_and_offsets": True,
        }
        arguments.output_dir.mkdir(mode=0o700)
        for name, document in (("detached-signatures.json", recipe), ("preparation-metadata.json", metadata)):
            with (arguments.output_dir / name).open("x", encoding="utf-8") as output:
                json.dump(document, output, indent=2, sort_keys=True)
                output.write("\n")
    print("Prepared verified public Hail v1.13.33 signatures and metadata; no publication was performed.")


if __name__ == "__main__":
    try:
        main()
    except PreparationError as error:
        print("Preparation refused: " + str(error), file=sys.stderr)
        raise SystemExit(1) from None
    except Exception as error:
        # Do not expose credential material, subprocess output or private paths
        # in unexpected failures. Preserve only the exception class for diagnosis.
        print("Preparation failed (" + type(error).__name__ + "); no success was recorded.", file=sys.stderr)
        raise SystemExit(1) from None
