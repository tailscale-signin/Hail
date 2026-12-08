#!/usr/bin/env bash
set -euo pipefail
umask 077
REPO=tailscale-signin/Hail
BRANCH=refs/heads/release/offline-signature-v1.13.30
SOURCE_SHA=181d917ae12ed127a340ed76972e6f2ff22e4c72
RUN=48007739882
RUN_ATTEMPT=1
ARTIFACT=16144881639
VERSION=1.13.30
TAG=v1.13.30
APK=Hail-v1.13.30.apk
FP=7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e
ZIP_SHA=d68a4c73647930912f7b0467e031ecc5e7cda7402afc69a9fb898dbb55ff69ea
UNSIGNED_SHA=eb1b462b9e23a37d69112bd195469f63ad77060682a4a75e636bfa41662bbc8e
SIGNED_SHA=0dbbfbb239f72067cc854fe8cc032e373edf25fdee27c9876d1080dcc43fea82
SIGNED_SIZE=11105432
CHECKSUM_SHA=1a7bd03c93217d4f04cf700064ce71c498e888dfcd18d8d123b58b268b96f3c7
# Preparation templates cannot sign, download or publish while any pin is unresolved.
for name in SOURCE_SHA RUN RUN_ATTEMPT ARTIFACT ZIP_SHA UNSIGNED_SHA SIGNED_SHA SIGNED_SIZE CHECKSUM_SHA; do
    if [[ "${!name}" == UNRESOLVED_* ]]; then
        echo "::error::Unresolved release pin: $name. No release action was attempted." >&2
        exit 1
    fi
done
[[ "$SOURCE_SHA" =~ ^[0-9a-f]{40}$ ]]
for name in RUN RUN_ATTEMPT ARTIFACT SIGNED_SIZE; do [[ "${!name}" =~ ^[1-9][0-9]*$ ]]; done
for name in ZIP_SHA UNSIGNED_SHA SIGNED_SHA CHECKSUM_SHA; do [[ "${!name}" =~ ^[0-9a-f]{64}$ ]]; done
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
test "$GITHUB_REPOSITORY" = "$REPO"
test "$GITHUB_REF" = "$BRANCH"
git merge-base --is-ancestor "$SOURCE_SHA" HEAD
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
assert_main() {
    test "$(gh api "repos/$REPO/git/ref/heads/main" --jq '.object.sha')" = "$SOURCE_SHA"
}
assert_main
gh api "repos/$REPO/actions/runs/$RUN" > "$WORK/source-run.json"
jq -e --arg sha "$SOURCE_SHA" --argjson attempt "$RUN_ATTEMPT" '.head_sha == $sha and .head_branch == "main" and .event == "push" and .status == "completed" and .conclusion == "success" and .run_attempt == $attempt and .path == ".github/workflows/android.yml"' "$WORK/source-run.json" > /dev/null
gh api --paginate --slurp "repos/$REPO/actions/runs/$RUN/attempts/$RUN_ATTEMPT/jobs?per_page=100" > "$WORK/jobs.json"
python3 - "$WORK/jobs.json" <<'PY'
import json,sys
pages=json.load(open(sys.argv[1]))
jobs=[j for p in pages for j in p['jobs']]
required={'build_candidate','verify','verify_shortcut_controls','verify_shortcut_icon_api_29','verify_shortcut_icon_api_30','verify_shortcuts','verify_nova','verify_firewall_migration','release_readiness'}
for name in sorted(required):
    m=[j for j in jobs if j['name']==name]
    assert len(m)==1 and m[0]['status']=='completed' and m[0]['conclusion']=='success',name
print("Verified all eight CI gates and release readiness.")
PY
gh api "repos/$REPO/actions/artifacts/$ARTIFACT" > "$WORK/artifact.json"
jq -e --arg digest "sha256:$ZIP_SHA" --arg sha "$SOURCE_SHA" --argjson run "$RUN" '.name == "Hail-unsigned-release" and .expired == false and .digest == $digest and .workflow_run.id == $run and .workflow_run.head_sha == $sha' "$WORK/artifact.json" >/dev/null
gh api "repos/$REPO/actions/artifacts/$ARTIFACT/zip" > "$WORK/artifact.zip"
printf '%s  %s\n' "$ZIP_SHA" "$WORK/artifact.zip" | sha256sum -c -
mkdir "$WORK/unsigned" "$WORK/signed" "$WORK/draft-check" "$WORK/public-check"
python3 - "$WORK/artifact.zip" "$WORK/unsigned" "$APK" <<'PYEXTRACT'
import pathlib, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as archive:
    names = archive.namelist()
    assert len(names) == len(set(names)) == 3
    assert set(names) == {sys.argv[3], 'SHA256SUMS', 'output-metadata.json'}
    for entry in archive.infolist():
        assert not entry.is_dir() and entry.file_size <= 256 * 1024 * 1024
        pathlib.Path(sys.argv[2], entry.filename).write_bytes(archive.read(entry))
PYEXTRACT
(cd "$WORK/unsigned" && sha256sum -c SHA256SUMS)
printf '%s  %s\n' "$UNSIGNED_SHA" "$WORK/unsigned/$APK" | sha256sum -c -
jq -e --arg version "$VERSION" --arg apk "$APK" '.applicationId == "com.aistra.hail" and (.elements|length) == 1 and .elements[0].versionCode == 67 and .elements[0].versionName == $version and .elements[0].outputFile == $apk' "$WORK/unsigned/output-metadata.json" >/dev/null
python3 "$SCRIPT_DIR/reconstruct_signed_apk.py" "$WORK/unsigned/$APK" "$SCRIPT_DIR/detached-signatures.json" "$WORK/signed/$APK"
printf '%s  %s\n' "$SIGNED_SHA" "$APK" > "$WORK/signed/$APK.sha256"
(cd "$WORK/signed" && sha256sum -c "$APK.sha256")
python3 - "$WORK/signed/$APK" "$SIGNED_SIZE" "$WORK/signed/$APK.sha256" "$CHECKSUM_SHA" <<'PYSIZES'
import hashlib, pathlib, sys
assert pathlib.Path(sys.argv[1]).stat().st_size == int(sys.argv[2])
checksum = pathlib.Path(sys.argv[3]).read_bytes()
assert len(checksum) == 84 and hashlib.sha256(checksum).hexdigest() == sys.argv[4]
PYSIZES
TOOLS="$ANDROID_HOME/build-tools/36.0.0"
test -x "$TOOLS/apksigner"
test -x "$TOOLS/aapt2"
test -x "$TOOLS/zipalign"
verify_signed() {
    local path="$1" report="$2"
    "$TOOLS/apksigner" verify --verbose --print-certs "$path" > "$report"
    grep -Fx 'Verified using v1 scheme (JAR signing): true' "$report"
    grep -Fx 'Verified using v2 scheme (APK Signature Scheme v2): true' "$report"
    mapfile -t certs < <(sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p' "$report")
    test "${#certs[@]}" -eq 1
    test "${certs[0]}" = "$FP"
    "$TOOLS/zipalign" -c -P 16 4 "$path"
    "$TOOLS/aapt2" dump badging "$path" > "$report.badging"
    python3 - "$report.badging" <<'PY'
import sys,re
line=open(sys.argv[1]).readline()
assert line.startswith('package:'),line
v=dict(re.findall(r"(\w+)='([^']*)'",line))
assert v['name']=='com.aistra.hail' and v['versionCode']=='67' and v['versionName']=='1.13.30',v
PY
}
verify_signed "$WORK/signed/$APK" "$WORK/signed-cert.txt"
# Verify the actual previous public release, not just a remembered fingerprint.
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.29/Hail-v1.13.29.apk" -o "$WORK/Hail-v1.13.29.apk"
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.29/Hail-v1.13.29.apk.sha256" -o "$WORK/previous.sha256"
python3 - "$WORK" <<'PY'
import hashlib,pathlib,sys
p=pathlib.Path(sys.argv[1])
assert hashlib.sha256((p/'Hail-v1.13.29.apk').read_bytes()).hexdigest() == (p/'previous.sha256').read_text().split()[0].lower() == '3d98dbe058301fb8ce7f45f1c13febe5acdaca205d72491038cdf3314b4fc178'
PY
"$TOOLS/apksigner" verify --print-certs "$WORK/Hail-v1.13.29.apk" > "$WORK/previous-cert.txt"
test "$(sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p' "$WORK/previous-cert.txt")" = "$FP"
echo "Android signature, prior public certificate, ZIP alignment, identity and APK checksum verified."
assert_main
# Resume the existing public release by immutable ID. Never create another release,
# move a tag, delete assets, or overwrite assets uploaded by another worker.
ID=474155366
assert_release() {
    assert_main
    test "$(gh api "repos/$REPO/git/ref/tags/$TAG" --jq '.object.sha')" = "$SOURCE_SHA"
    gh api "repos/$REPO/releases/$ID" > "$WORK/existing.json"
    python3 - "$WORK/existing.json" "$ID" "$TAG" "$APK" "$SIGNED_SHA" "$SIGNED_SIZE" "$CHECKSUM_SHA" <<'PYEXISTING'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['id']==int(sys.argv[2]) and r['tag_name']==sys.argv[3]
assert r['draft'] is False and r['prerelease'] is False and r['published_at'] is not None
expected={sys.argv[4]:(int(sys.argv[6]),sys.argv[5]),sys.argv[4]+'.sha256':(84,sys.argv[7])}
seen=set()
for a in r['assets']:
    name=a['name']
    assert name not in seen and name in expected
    seen.add(name)
    size,digest=expected[name]
    assert a['state']=='uploaded' and a['size']==size and a['digest']=='sha256:'+digest
PYEXISTING
}
assert_release
for name in "$APK" "$APK.sha256"; do
    assert_release
    if jq -e --arg n "$name" '.assets|any(.name==$n)' "$WORK/existing.json" >/dev/null; then
        echo "Identical verified asset already present: $name"
        continue
    fi
    curl --fail-with-body --silent --show-error --request POST \
        -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" \
        -H "Content-Type: application/octet-stream" --data-binary "@$WORK/signed/$name" \
        "https://uploads.github.com/repos/$REPO/releases/$ID/assets?name=$name" > "$WORK/upload-$name.json"
    jq -e --arg n "$name" '.name==$n and .state=="uploaded" and (.id|type)=="number"' "$WORK/upload-$name.json" >/dev/null
done
assert_release
jq -e '(.assets|length)==2' "$WORK/existing.json" >/dev/null
for name in "$APK" "$APK.sha256"; do
    curl --fail --silent --show-error --location --retry 6 --retry-all-errors --retry-delay 5 "https://github.com/$REPO/releases/download/$TAG/$name" -o "$WORK/public-check/$name"
done
(cd "$WORK/public-check" && sha256sum -c "$APK.sha256")
cmp "$WORK/public-check/$APK" "$WORK/signed/$APK"
cmp "$WORK/public-check/$APK.sha256" "$WORK/signed/$APK.sha256"
verify_signed "$WORK/public-check/$APK" "$WORK/public-cert.txt"
assert_release
echo "Public signed Hail release verified: https://github.com/$REPO/releases/tag/$TAG"
printf 'Verified Hail %s (67) public assets.\nSource SHA: %s\nAPK SHA-256: %s\nSigner SHA-256: %s\n' "$VERSION" "$SOURCE_SHA" "$SIGNED_SHA" "$FP" >> "$GITHUB_STEP_SUMMARY"
