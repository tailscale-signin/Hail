#!/usr/bin/env bash
set -euo pipefail
umask 077
export PYTHONOPTIMIZE=0
REPO=tailscale-signin/Hail
BRANCH=refs/heads/release/offline-signature-v1.13.35
SOURCE_SHA=aca346e9a6e97ca94b5c20dc4f4bd0fce7da7fc9
RUN=50548060392
RUN_ATTEMPT=1
ARTIFACT=17333709426
VERSION=1.13.35
TAG=v1.13.35
APK=Hail-v1.13.35.apk
FP=7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e
ZIP_SHA=90af2654c33229a9f35d66615d491576f710c79d46ad249d21ad23e53275a71e
UNSIGNED_SHA=8ca839b65de6fb737b59912431214b074d63a0cd06d8bfe40971570c9c1fdd63
SIGNED_SHA=f28745cfc409d351a21b2267a56dcfb68d1e652d691a7876b2028b7899ba22b6
SIGNED_SIZE=11743594
CHECKSUM_SHA=6955056fb9f6ffc5c701dde5185f804d5f9258c46fccd730852f6e37969f9ecd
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
# Validate the complete public recipe before downloading or mutating any release.
python3 - "$SCRIPT_DIR/detached-signatures.json" "$UNSIGNED_SHA" "$SIGNED_SHA" <<'PYPREP'
import base64, json, pathlib, sys
recipe = json.loads(pathlib.Path(sys.argv[1]).read_text())
if set(recipe) != {'unsigned_sha256', 'v1_cms', 'v2_signature', 'signed_sha256'}:
    raise SystemExit('Unexpected detached-signature recipe fields')
if recipe['unsigned_sha256'] != sys.argv[2] or recipe['signed_sha256'] != sys.argv[3]:
    raise SystemExit('Detached-signature recipe does not match release pins')
cms = base64.b64decode(recipe['v1_cms'], validate=True)
signature = base64.b64decode(recipe['v2_signature'], validate=True)
if not 1 <= len(cms) <= 1024 * 1024 or len(signature) != 512:
    raise SystemExit('Missing or invalid detached signatures')
PYPREP
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
test "$GITHUB_REPOSITORY" = "$REPO"
test "$GITHUB_REF" = "$BRANCH"
test "$(git rev-parse HEAD^)" = "$SOURCE_SHA"
git diff --exit-code "$SOURCE_SHA" HEAD -- .github/scripts/verify_release_signer.py "release-notes/$VERSION.md"
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
assert_main() {
    test "$(gh api "repos/$REPO/git/ref/heads/main" --jq '.object.sha')" = "$SOURCE_SHA"
}
assert_latest_previous() {
    test "$(gh api "repos/$REPO/releases/latest" --jq '.tag_name')" = "v1.13.33"
}
assert_source_run() {
gh api "repos/$REPO/actions/runs/$RUN" > "$WORK/source-run.json"
jq -e --arg sha "$SOURCE_SHA" --argjson attempt "$RUN_ATTEMPT" '.head_sha == $sha and .head_branch == "main" and .event == "push" and .status == "completed" and .conclusion == "success" and .run_attempt == $attempt and .path == ".github/workflows/android.yml"' "$WORK/source-run.json" > /dev/null
gh api --paginate --slurp "repos/$REPO/actions/runs/$RUN/attempts/$RUN_ATTEMPT/jobs?per_page=100" > "$WORK/jobs.json"
python3 - "$WORK/jobs.json" "$RUN" "$RUN_ATTEMPT" "$SOURCE_SHA" <<'PY'
import json,sys
pages=json.load(open(sys.argv[1]))
jobs=[j for p in pages for j in p['jobs']]
assert pages and all(p['total_count']==len(jobs) for p in pages), 'Incomplete jobs evidence'
required={'build_candidate','verify','verify_shortcut_controls','verify_shortcut_icon_api_29','verify_shortcut_icon_api_30','verify_shortcuts','verify_nova','verify_firewall_migration','release_readiness','verify_platform_api_23','verify_platform_api_37'}
assert all(j['conclusion']=='success' for j in jobs if j['name'].startswith('verify'))
for name in sorted(required):
    m=[j for j in jobs if j['name']==name]
    assert len(m)==1 and m[0]['status']=='completed' and m[0]['conclusion']=='success',name
    assert m[0]['run_id']==int(sys.argv[2]) and m[0]['run_attempt']==int(sys.argv[3]) and m[0]['head_sha']==sys.argv[4],name
publish=[j for j in jobs if j['name']=='publish']
assert len(publish)==1 and publish[0]['status']=='completed' and publish[0]['conclusion']=='skipped', 'Offline route is not the selected publication path'
assert publish[0]['run_id']==int(sys.argv[2]) and publish[0]['run_attempt']==int(sys.argv[3]) and publish[0]['head_sha']==sys.argv[4]
print("Verified all ten CI gates, release readiness and offline publication route.")
PY
}
assert_artifact() {
gh api "repos/$REPO/actions/artifacts/$ARTIFACT" > "$WORK/artifact.json"
jq -e --arg digest "sha256:$ZIP_SHA" --arg sha "$SOURCE_SHA" --argjson run "$RUN" --argjson artifact "$ARTIFACT" '.id == $artifact and .name == "Hail-unsigned-release" and .expired == false and .digest == $digest and .workflow_run.id == $run and .workflow_run.head_sha == $sha' "$WORK/artifact.json" >/dev/null
}
assert_main
assert_source_run
assert_artifact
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
jq -e --arg version "$VERSION" --arg apk "$APK" '.applicationId == "com.aistra.hail" and (.elements|length) == 1 and .elements[0].versionCode == 72 and .elements[0].versionName == $version and .elements[0].outputFile == $apk' "$WORK/unsigned/output-metadata.json" >/dev/null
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
    python3 .github/scripts/verify_release_signer.py "$path" --tools "$TOOLS" --version "$VERSION" --checksum "$path.sha256"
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
assert v['name']=='com.aistra.hail' and v['versionCode']=='72' and v['versionName']=='1.13.35',v
PY
}
verify_signed "$WORK/signed/$APK" "$WORK/signed-cert.txt"
# Verify the actual previous public release, not just a remembered fingerprint.
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.33/Hail-v1.13.33.apk" -o "$WORK/Hail-v1.13.33.apk"
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.33/Hail-v1.13.33.apk.sha256" -o "$WORK/previous.sha256"
python3 - "$WORK" <<'PY'
import hashlib,pathlib,sys
p=pathlib.Path(sys.argv[1])
assert hashlib.sha256((p/'Hail-v1.13.33.apk').read_bytes()).hexdigest() == (p/'previous.sha256').read_text().split()[0].lower() == '5b8625adeefd71f26e295d37c0d7c603cda619b07dda63844d8e9e65430778d1'
PY
"$TOOLS/apksigner" verify --print-certs "$WORK/Hail-v1.13.33.apk" > "$WORK/previous-cert.txt"
test "$(sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p' "$WORK/previous-cert.txt")" = "$FP"
echo "Android signature, prior public certificate, ZIP alignment, identity and APK checksum verified."
assert_main
# Create one verified draft from the pinned source; never overwrite or reuse a conflicting tag or release.
# The previously published version must still be latest; a concurrent release stops publication.
assert_source_run
assert_artifact
assert_latest_previous
test -s "release-notes/$VERSION.md"
assert_main
gh api --paginate --slurp "repos/$REPO/releases?per_page=100" > "$WORK/releases.json"
jq -e --arg tag "$TAG" '[.[][] | select(.tag_name==$tag)] | length==0' "$WORK/releases.json" >/dev/null
if git ls-remote --exit-code --tags origin "refs/tags/$TAG" >/dev/null; then echo 'Tag already exists; refusing replacement.' >&2; exit 1; else test "$?" -eq 2; fi
assert_main
assert_latest_previous
gh release create "$TAG" "$WORK/signed/$APK" "$WORK/signed/$APK.sha256" --repo "$REPO" --draft --target "$SOURCE_SHA" --title "Hail $VERSION" --notes-file "release-notes/$VERSION.md"
gh api --paginate --slurp "repos/$REPO/releases?per_page=100" > "$WORK/created.json"
ID=$(jq -er --arg tag "$TAG" '[.[][] | select(.tag_name==$tag)] | if length==1 then .[0].id else error("Expected one release") end' "$WORK/created.json")
[[ "$ID" =~ ^[0-9]+$ ]]
check_release() {
    gh api "repos/$REPO/releases/$ID" > "$WORK/release.json"
    python3 - "$WORK/release.json" "$ID" "$TAG" "$SOURCE_SHA" "$APK" "$SIGNED_SHA" "$SIGNED_SIZE" "$CHECKSUM_SHA" "$1" <<'PYRELEASE'
import json,sys
r=json.load(open(sys.argv[1])); assert r['id']==int(sys.argv[2]) and r['tag_name']==sys.argv[3] and r['target_commitish']==sys.argv[4]
assert r['draft']==(sys.argv[9]=='draft') and not r['prerelease']
expected={sys.argv[5]:(int(sys.argv[7]),'sha256:'+sys.argv[6]),sys.argv[5]+'.sha256':(84,'sha256:'+sys.argv[8])}
assert len(r['assets'])==2 and {a['name']:(a['size'],a['digest']) for a in r['assets'] if a['state']=='uploaded'}==expected
PYRELEASE
}
check_release draft
gh release download "$TAG" --repo "$REPO" --dir "$WORK/draft-check" --pattern "$APK" --pattern "$APK.sha256"
(cd "$WORK/draft-check" && sha256sum -c "$APK.sha256")
cmp "$WORK/signed/$APK" "$WORK/draft-check/$APK"
cmp "$WORK/signed/$APK.sha256" "$WORK/draft-check/$APK.sha256"
verify_signed "$WORK/draft-check/$APK" "$WORK/draft-cert.txt"
assert_main
if tags=$(git ls-remote --exit-code --tags origin "refs/tags/$TAG" "refs/tags/$TAG^{}"); then
    resolved=$(printf '%s\n' "$tags" | awk '$2 ~ /\^\{\}$/ {print $1}'); if [[ -z "$resolved" ]]; then resolved=$(printf '%s\n' "$tags" | awk 'NR==1 {print $1}'); fi
    test "$resolved" = "$SOURCE_SHA"
else test "$?" -eq 2; fi
assert_source_run
assert_artifact
check_release draft
assert_main
assert_latest_previous
gh api --method PATCH "repos/$REPO/releases/$ID" -F draft=false -f make_latest=true > "$WORK/published.json"
git fetch --no-tags origin "refs/tags/$TAG"
test "$(git rev-parse 'FETCH_HEAD^{commit}')" = "$SOURCE_SHA"
check_release public
for name in "$APK" "$APK.sha256"; do
    curl --fail --silent --show-error --location --retry 6 --retry-all-errors --retry-delay 5 "https://github.com/$REPO/releases/download/$TAG/$name" -o "$WORK/public-check/$name"
done
(cd "$WORK/public-check" && sha256sum -c "$APK.sha256")
cmp "$WORK/public-check/$APK" "$WORK/signed/$APK"
cmp "$WORK/public-check/$APK.sha256" "$WORK/signed/$APK.sha256"
verify_signed "$WORK/public-check/$APK" "$WORK/public-cert.txt"
gh api "repos/$REPO/releases/latest" | jq -e --arg tag "$TAG" '.tag_name == $tag and (.draft|not) and (.prerelease|not)' >/dev/null
echo "Public signed Hail release verified: https://github.com/$REPO/releases/tag/$TAG"
printf 'Verified Hail %s (72) public assets.\nSource SHA: %s\nAPK SHA-256: %s\nSigner SHA-256: %s\n' "$VERSION" "$SOURCE_SHA" "$SIGNED_SHA" "$FP" >> "$GITHUB_STEP_SUMMARY"
