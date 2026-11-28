#!/usr/bin/env python3
"""Complete the one inspected Hail draft without holding its signing key.

This delivery branch may add only this script, its workflow, the signed public
APK, and its manifest. The release tag targets the unchanged, tested main
commit. Only draft 461944587 and its two inspected asset IDs are eligible.
No release, tag, or asset is created, replaced, or deleted by this recovery.

Local --verify-files validates public files only and cannot call GitHub or
publish anything. The --publish route requires the exact Actions push context.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import urllib.request
import zipfile


REPOSITORY = "tailscale-signin/Hail"
SOURCE = '600aed25c633b2187f1b9339f96976d1bf5ff665'
BRANCH = "release/complete-v1.13.9"
RUN_ID = 46200786211
ARTIFACT_ID = 15285289976
ARTIFACT_SHA256 = '045cb8601dba9540a56a7c81bce99ff4fd45d0acc509853ab2e5fd4cde320be1'
UNSIGNED_SHA256 = 'cb1d24dd892346d7148e0e70679d84e165bc5b9f3d4ac834d8705cf4f2ce9a26'
SIGNED_SHA256 = 'a3568cd605572336e7ad66a99a90a927445d1a00d98f3e091ee9dfda0214efcf'
SIGNER_SHA256 = "7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e"
VERSION = "1.13.9"
VERSION_CODE = 46
APPLICATION_ID = "com.aistra.hail"
FILENAME = "Hail-v1.13.9.apk"
TAG = "v1.13.9"
RELEASE_ID = 461944587
ASSET_IDS = {FILENAME: 806417576, FILENAME + ".sha256": 806417580}
RELEASE_CREATED_AT = "2026-11-28T23:48:58Z"
REQUIRED_JOBS = {
    "build_candidate", "verify", "verify_shortcuts", "verify_nova",
    "verify_shortcut_controls", "verify_shortcut_icon_api_29",
    "verify_shortcut_icon_api_30", "release_readiness"
}
DELIVERY_FILES = {
    ".github/workflows/publish-offline-1.13.9.yml",
    ".github/scripts/publish-offline-1.13.9.py",
    f".release-staging/{FILENAME}",
    ".release-staging/release.json",
}
# These are the exact entries produced by the existing RSA signing key.
# No broad META-INF exclusion is allowed: dependency metadata remains compared.
SIGNATURE_FILES = {
    "META-INF/MANIFEST.MF", "META-INF/HAIL-REL.SF", "META-INF/HAIL-REL.RSA"
}
EXPECTED_MANIFEST = {
    "schemaVersion": 1,
    "repository": REPOSITORY,
    "sourceCommit": SOURCE,
    "sourceRunId": RUN_ID,
    "unsignedArtifactId": ARTIFACT_ID,
    "unsignedArtifactSha256": ARTIFACT_SHA256,
    "version": VERSION,
    "versionCode": VERSION_CODE,
    "applicationId": APPLICATION_ID,
    "signerSha256": SIGNER_SHA256,
    "apk": FILENAME,
    "apkSha256": SIGNED_SHA256,
}


class GateError(RuntimeError):
    pass


def require(condition, message):
    if not condition:
        raise GateError(message)


def sha256(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def command(arguments, *, input_text=None):
    result = subprocess.run(
        [str(value) for value in arguments], input=input_text, text=True,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False,
    )
    require(
        result.returncode == 0,
        f"Command failed ({arguments[0]}): {result.stderr.strip()[:2000]}",
    )
    return result.stdout


def api(endpoint, *, data=None, paginate=False):
    arguments = ["gh", "api", "-H", "X-GitHub-Api-Version: 2022-11-28",
                 "-H", "Accept: application/vnd.github+json", "-H", "Cache-Control: no-cache", endpoint]
    if paginate:
        arguments += ["--paginate", "--slurp"]
    if data is not None:
        arguments += ["--method", "PATCH", "--input", "-"]
    return json.loads(command(arguments, input_text=None if data is None else json.dumps(data)))


def download(endpoint, destination, *, accept="application/octet-stream"):
    with Path(destination).open("xb") as output:
        result = subprocess.run(
            ["gh", "api", "-H", f"Accept: {accept}", endpoint],
            stdout=output, stderr=subprocess.PIPE, text=True, check=False,
        )
    require(result.returncode == 0, f"Artifact or asset download failed: {result.stderr.strip()[:2000]}")


def no_duplicate_keys(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate JSON field: {key}")
        result[key] = value
    return result


def verify_manifest(path):
    path = Path(path)
    require(path.is_file() and not path.is_symlink(), "Manifest must be a regular file")
    require(path.stat().st_size < 8192, "Manifest exceeds the expected size")
    value = json.loads(path.read_text(), object_pairs_hook=no_duplicate_keys)
    require(value == EXPECTED_MANIFEST, "Release manifest differs from the pinned release")
    # Python considers True equal to 1; reject this ambiguity explicitly.
    for key, expected in EXPECTED_MANIFEST.items():
        require(type(value[key]) is type(expected), f"Incorrect type for manifest field {key}")
    return value


def checked_zip_members(archive):
    members = archive.infolist()
    names = [entry.filename for entry in members]
    require(len(names) == len(set(names)), "ZIP contains duplicate entry names")
    total = 0
    for entry in members:
        name = entry.filename
        path = PurePosixPath(name)
        require(not path.is_absolute() and ".." not in path.parts and "\\" not in name,
                "ZIP contains an unsafe path")
        require(str(path) == name.rstrip("/"), "ZIP contains a noncanonical path")
        require(not entry.flag_bits & 1, "Encrypted ZIP entries are not accepted")
        require(not stat.S_ISLNK(entry.external_attr >> 16), "ZIP symlinks are not accepted")
        total += entry.file_size
    require(total < 128 * 1024 * 1024, "ZIP expands beyond the expected size")
    return {entry.filename for entry in members if not entry.is_dir()}


def compare_apk_payloads(unsigned, signed):
    with zipfile.ZipFile(unsigned) as original, zipfile.ZipFile(signed) as delivered:
        before = checked_zip_members(original)
        after = checked_zip_members(delivered)
        require(not before & SIGNATURE_FILES, "The candidate unexpectedly contains v1 signatures")
        require(after == before | SIGNATURE_FILES, "Signed APK has unexpected added or missing entries")
        for name in sorted(before):
            require(original.read(name) == delivered.read(name), f"APK payload differs at {name}")
        return len(before)


def verify_files(manifest_path, signed_apk, artifact, sdk, work):
    verify_manifest(manifest_path)
    signed_apk, artifact, sdk = map(Path, (signed_apk, artifact, sdk))
    require(signed_apk.is_file() and not signed_apk.is_symlink(), "APK must be a regular file")
    require(sha256(signed_apk) == SIGNED_SHA256, "Signed APK checksum differs")
    require(sha256(artifact) == ARTIFACT_SHA256, "Unsigned artifact ZIP checksum differs")
    with zipfile.ZipFile(artifact) as archive:
        require(checked_zip_members(archive) == {FILENAME, "SHA256SUMS", "output-metadata.json"},
                "Unsigned artifact has unexpected contents")
        metadata = json.loads(archive.read("output-metadata.json"))
        require(metadata["applicationId"] == APPLICATION_ID and metadata["variantName"] == "release",
                "Candidate metadata identifies a different app or build variant")
        elements = metadata["elements"]
        require(len(elements) == 1, "Expected one standalone candidate APK")
        element = elements[0]
        require(element["versionName"] == VERSION and element["versionCode"] == VERSION_CODE
                and element["outputFile"] == FILENAME and element["filters"] == [],
                "Candidate metadata identifies a different version or APK")
        require(archive.read("SHA256SUMS").decode() == f"{UNSIGNED_SHA256}  {FILENAME}\n",
                "Candidate checksum record differs")
        unsigned = work / "unsigned.apk"
        unsigned.write_bytes(archive.read(FILENAME))
    require(sha256(unsigned) == UNSIGNED_SHA256, "Unsigned APK checksum differs")
    entries = compare_apk_payloads(unsigned, signed_apk)
    command([sdk / "zipalign", "-c", "-P", "16", "4", signed_apk])
    certificate = command([sdk / "apksigner", "verify", "--verbose", "--print-certs", signed_apk])
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$", certificate, re.M)
    require([value.lower() for value in fingerprints] == [SIGNER_SHA256],
            "Signed APK does not use exactly the existing fork certificate")
    for scheme in ("v1 scheme (JAR signing)", "v2 scheme (APK Signature Scheme v2)",
                   "v3 scheme (APK Signature Scheme v3)"):
        require(f"Verified using {scheme}: true" in certificate, f"APK verification failed for {scheme}")
    badging = command([sdk / "aapt2", "dump", "badging", signed_apk])
    package = dict(re.findall(r"(\w+)='([^']*)'", badging.splitlines()[0]))
    require(package.get("name") == APPLICATION_ID and package.get("versionName") == VERSION
            and package.get("versionCode") == str(VERSION_CODE), "Signed APK package or version differs")
    require(re.search(r"^(?:minSdkVersion|sdkVersion):'23'$", badging, re.M),
            "Signed APK minimum Android version differs")
    print(f"Verified {APPLICATION_ID} {VERSION} ({VERSION_CODE}), original certificate, alignment, "
          f"and {entries} unchanged candidate payload entries.", flush=True)


def verify_checkout():
    require(os.environ.get("GITHUB_ACTIONS") == "true", "Publication requires GitHub Actions")
    require(os.environ.get("GITHUB_REPOSITORY") == REPOSITORY, "Unexpected repository")
    require(os.environ.get("GITHUB_REF") == f"refs/heads/{BRANCH}", "Unexpected delivery branch")
    require(os.environ.get("GITHUB_EVENT_NAME") == "push", "Publication requires the explicit branch push")
    require(os.environ.get("GH_TOKEN"), "The workflow token is missing")
    head = command(["git", "rev-parse", "HEAD"]).strip()
    require(head == os.environ.get("GITHUB_SHA"), "Checkout differs from the triggering commit")
    require(command(["git", "rev-list", "--parents", "-n", "1", "HEAD"]).split() == [head, SOURCE],
            "Delivery commit must have exactly the verified main commit as its parent")
    changes = command(["git", "diff", "--name-status", SOURCE, "HEAD"]).splitlines()
    require(set(changes) == {f"A\t{name}" for name in DELIVERY_FILES},
            "Delivery branch changed files outside the four approved additions")
    tree = command(["git", "ls-tree", "-r", "HEAD", "--", *sorted(DELIVERY_FILES)]).splitlines()
    require(len(tree) == len(DELIVERY_FILES) and all(line.startswith("100644 blob ") for line in tree),
            "Delivery files must be ordinary nonexecutable blobs")
    require(not command(["git", "status", "--porcelain", "--untracked-files=no"]).strip(),
            "Tracked checkout files have been modified")
    config = command(["git", "show", f"{SOURCE}:app/build.gradle.kts"])
    for expression in (rf'applicationId\s*=\s*"{re.escape(APPLICATION_ID)}"',
                       rf'versionName\s*=\s*"{re.escape(VERSION)}"',
                       rf'versionCode\s*=\s*{VERSION_CODE}\b'):
        require(re.search(expression, config), "Source build configuration differs from the pinned release")
    return head


def verify_heads(head):
    for branch, expected in (("main", SOURCE), (BRANCH, head)):
        ref = api(f"repos/{REPOSITORY}/git/ref/heads/{branch}")
        require(ref["object"]["type"] == "commit" and ref["object"]["sha"] == expected,
                f"Branch {branch} moved; refusing to publish")


def verify_source_run():
    run = api(f"repos/{REPOSITORY}/actions/runs/{RUN_ID}")
    require(run["id"] == RUN_ID and run["status"] == "completed" and run["conclusion"] == "success"
            and run["head_sha"] == SOURCE and run["head_branch"] == "main" and run["event"] == "push"
            and run["path"] == ".github/workflows/android.yml"
            and run["repository"]["full_name"] == REPOSITORY
            and run["head_repository"]["full_name"] == REPOSITORY,
            "The pinned source workflow is not a successful main verification")
    pages = api(f"repos/{REPOSITORY}/actions/runs/{RUN_ID}/jobs?filter=latest&per_page=100", paginate=True)
    jobs = [job for page in pages for job in page["jobs"]]
    for name in sorted(REQUIRED_JOBS):
        matching = [job for job in jobs if job["name"] == name]
        require(len(matching) == 1 and matching[0]["status"] == "completed"
                and matching[0]["conclusion"] == "success" and matching[0]["head_sha"] == SOURCE,
                f"Required source job did not succeed exactly once: {name}")
    artifact = api(f"repos/{REPOSITORY}/actions/artifacts/{ARTIFACT_ID}")
    provenance = artifact["workflow_run"]
    require(artifact["id"] == ARTIFACT_ID and artifact["name"] == "Hail-unsigned-release"
            and artifact["expired"] is False and artifact["digest"] == "sha256:" + ARTIFACT_SHA256
            and provenance["id"] == RUN_ID and provenance["head_sha"] == SOURCE
            and provenance["head_branch"] == "main"
            and provenance["repository_id"] == run["repository"]["id"]
            and provenance["head_repository_id"] == run["repository"]["id"],
            "Unsigned artifact provenance differs from the verified source")
    return run["run_attempt"], artifact["size_in_bytes"]


def releases_for_tag():
    pages = api(f"repos/{REPOSITORY}/releases?per_page=100", paginate=True)
    return [release for page in pages for release in page if release["tag_name"] == TAG]


def tag_target():
    # A successful empty ref listing distinguishes absence from authentication/network errors.
    refs = api(f"repos/{REPOSITORY}/git/matching-refs/tags/{TAG}")
    exact = [ref for ref in refs if ref["ref"] == f"refs/tags/{TAG}"]
    require(len(exact) <= 1, "Duplicate exact tag refs")
    if not exact:
        return None
    item = exact[0]["object"]
    for _ in range(8):
        if item["type"] == "commit":
            return item["sha"]
        require(item["type"] == "tag", "Release tag does not resolve to a commit")
        item = api(f"repos/{REPOSITORY}/git/tags/{item['sha']}")["object"]
    raise GateError("Release tag nesting exceeds the expected depth")


def verify_release(release, files, notes, *, draft):
    require(release["id"] == RELEASE_ID and release["created_at"] == RELEASE_CREATED_AT,
            "Release identity differs from the inspected draft")
    require(release["draft"] is draft and release["prerelease"] is False
            and release["tag_name"] == TAG and release["target_commitish"] == SOURCE,
            "Release status, source, or tag differs")
    require(release["name"] == f"Hail {VERSION}" and release["body"] == notes,
            "Release title or notes differ from the tested source")
    assets = release["assets"]
    require(len(assets) == len(files), "Release asset count differs")
    require({asset["name"] for asset in assets} == {path.name for path in files},
            "Release asset names differ")
    for path in files:
        asset = next(asset for asset in assets if asset["name"] == path.name)
        require(asset["id"] == ASSET_IDS[path.name]
                and asset["state"] == "uploaded" and asset["size"] == path.stat().st_size
                and asset["digest"] == "sha256:" + sha256(path),
                f"Uploaded asset metadata differs: {path.name}")


def publish(sdk):
    head = verify_checkout()
    verify_heads(head)
    require([item["id"] for item in releases_for_tag()] == [RELEASE_ID],
            "Expected exactly the one inspected release draft")
    require(tag_target() in (None, SOURCE), "The release tag points at a different source")
    attempt, artifact_size = verify_source_run()
    print(f"The pinned main commit and all {len(REQUIRED_JOBS)} required source jobs are verified.", flush=True)
    with tempfile.TemporaryDirectory(prefix="hail-release-", dir=os.environ.get("RUNNER_TEMP")) as temporary:
        work = Path(temporary)
        artifact = work / "unsigned-artifact.zip"
        # The artifact archive endpoint negotiates JSON before redirecting to ZIP.
        # Release asset endpoints instead require octet-stream for binary content.
        download(f"repos/{REPOSITORY}/actions/artifacts/{ARTIFACT_ID}/zip", artifact,
                 accept="application/vnd.github+json")
        require(artifact.stat().st_size == artifact_size, "Downloaded artifact size differs")
        signed_apk = Path(".release-staging") / FILENAME
        verify_files(".release-staging/release.json", signed_apk, artifact, sdk, work)
        published_apk = work / FILENAME
        shutil.copyfile(signed_apk, published_apk)
        checksum = work / f"{FILENAME}.sha256"
        checksum.write_text(f"{SIGNED_SHA256}  {FILENAME}\n")
        files = [published_apk, checksum]
        notes = command(["git", "show", f"{SOURCE}:release-notes/{VERSION}.md"])
        verify_heads(head)
        release_id = RELEASE_ID
        endpoint = f"repos/{REPOSITORY}/releases/{release_id}"
        draft = api(endpoint)
        require(type(draft["draft"]) is bool, "Invalid draft status")
        verify_release(draft, files, notes, draft=draft["draft"])
        print("Verifying the existing draft's exact two uploaded assets.", flush=True)
        downloaded = work / "uploaded-readback"
        downloaded.mkdir()
        for path in files:
            asset = next(asset for asset in draft["assets"] if asset["name"] == path.name)
            copy = downloaded / path.name
            download(f"repos/{REPOSITORY}/releases/assets/{asset['id']}", copy)
            require(copy.read_bytes() == path.read_bytes(), f"Uploaded asset bytes differ: {path.name}")
        require(sha256(downloaded / FILENAME) == SIGNED_SHA256, "Uploaded APK checksum differs")
        verify_heads(head)
        current_attempt, current_size = verify_source_run()
        require((current_attempt, current_size) == (attempt, artifact_size),
                "Source verification changed during publication")
        require([item["id"] for item in releases_for_tag()] == [release_id],
                "The release list changed during publication")
        # GitHub can defer creating a draft's new tag until publication.
        # Absence is valid here; an existing tag must already target the source.
        require(tag_target() in (None, SOURCE), "Draft tag points at a different source")
        current = api(endpoint)
        require(type(current["draft"]) is bool, "Invalid draft status")
        verify_release(current, files, notes, draft=current["draft"])
        if current["draft"]:
            print("Uploaded bytes and all publication gates passed; publishing the inspected draft.", flush=True)
            published = api(endpoint, data={"draft": False, "prerelease": False, "make_latest": "true"})
        else:
            print("The inspected release is already public; verifying its unchanged bytes and tag.", flush=True)
            published = current
        verify_release(published, files, notes, draft=False)
        require(tag_target() == SOURCE, "Published tag does not resolve to the tested source")
        require(api(f"repos/{REPOSITORY}/releases/latest")["id"] == release_id,
                "Published release was not marked latest")
        # Independently confirm that unauthenticated readers can see the release.
        url = f"https://api.github.com/repos/{REPOSITORY}/releases/tags/{TAG}"
        request = urllib.request.Request(url, headers={"Accept": "application/vnd.github+json",
                                                     "User-Agent": "Hail-release-verifier"})
        with urllib.request.urlopen(request, timeout=60) as response:
            public = json.load(response)
        require(public["id"] == release_id, "Public release ID differs")
        verify_release(public, files, notes, draft=False)
        expected_url = f"https://github.com/{REPOSITORY}/releases/tag/{TAG}"
        require(public["html_url"] == expected_url, "Public release URL differs")
        print(expected_url, flush=True)
        summary = os.environ.get("GITHUB_STEP_SUMMARY")
        if summary:
            with open(summary, "a") as output:
                output.write(f"## Published Hail {VERSION}\n\n[Release page]({expected_url})\n\n"
                             f"Source: `{SOURCE}`\n\nVerified source run: `{RUN_ID}`\n\n"
                             f"APK SHA-256: `{SIGNED_SHA256}`\n\n"
                             "Original fork certificate and exact candidate payload verified; "
                             "both uploaded assets downloaded and compared byte for byte.\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--publish", action="store_true")
    mode.add_argument("--verify-files", metavar="UNSIGNED_ARTIFACT_ZIP", type=Path)
    parser.add_argument("--manifest", type=Path, default=Path(".release-staging/release.json"))
    parser.add_argument("--apk", type=Path, default=Path(".release-staging") / FILENAME)
    parser.add_argument("--sdk-tools", type=Path,
                        default=Path(os.environ.get("ANDROID_HOME", "/nonexistent")) / "build-tools/36.0.0")
    arguments = parser.parse_args()
    if arguments.publish:
        publish(arguments.sdk_tools)
    else:
        with tempfile.TemporaryDirectory(prefix="hail-release-file-check-") as temporary:
            verify_files(arguments.manifest, arguments.apk, arguments.verify_files,
                         arguments.sdk_tools, Path(temporary))


if __name__ == "__main__":
    try:
        main()
    except (GateError, OSError, ValueError, KeyError, zipfile.BadZipFile) as error:
        print(f"::error::{error}", file=sys.stderr)
        sys.exit(1)
