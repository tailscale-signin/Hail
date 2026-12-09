#!/usr/bin/env bash
set -euo pipefail
umask 077
REPO=tailscale-signin/Hail
BRANCH=refs/heads/release/offline-signature-v1.13.32
SOURCE_SHA=c360298a24f6886fd64655b07929b650c90d1a10
RUN=48289486123
RUN_ATTEMPT=1
ARTIFACT=16279290101
VERSION=1.13.32
TAG=v1.13.32
APK=Hail-v1.13.32.apk
FP=7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e
ZIP_SHA=342145bcd2c222f53435ce73d50226e8fa8fe88e72bb94715bf1c2f5f6c46af5
UNSIGNED_SHA=33c89d065868bd1e746cd0b923120e6daa98445e1e340eda0fdd2fadb56a2454
SIGNED_SHA=4a330b0379dc63f96b3e882a4dbbb558143f3096a180a360c352f4cdf92ce67d
SIGNED_SIZE=11124384
CHECKSUM_SHA=2101bfcb5234d16d4aff141174742e37411a22de732b9a3b441f1d6cf7e007ab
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
publish=[j for j in jobs if j['name']=='publish']
assert len(publish)==1 and publish[0]['status']=='completed' and publish[0]['conclusion']=='skipped', 'Offline route is not the selected publication path'
print("Verified all eight CI gates, release readiness and offline publication route.")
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
jq -e --arg version "$VERSION" --arg apk "$APK" '.applicationId == "com.aistra.hail" and (.elements|length) == 1 and .elements[0].versionCode == 69 and .elements[0].versionName == $version and .elements[0].outputFile == $apk' "$WORK/unsigned/output-metadata.json" >/dev/null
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
assert v['name']=='com.aistra.hail' and v['versionCode']=='69' and v['versionName']=='1.13.32',v
PY
}
verify_signed "$WORK/signed/$APK" "$WORK/signed-cert.txt"
# Verify the actual previous public release, not just a remembered fingerprint.
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.31/Hail-v1.13.31.apk" -o "$WORK/Hail-v1.13.31.apk"
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.31/Hail-v1.13.31.apk.sha256" -o "$WORK/previous.sha256"
python3 - "$WORK" <<'PY'
import hashlib,pathlib,sys
p=pathlib.Path(sys.argv[1])
assert hashlib.sha256((p/'Hail-v1.13.31.apk').read_bytes()).hexdigest() == (p/'previous.sha256').read_text().split()[0].lower() == 'c57facf1f00381ce6bd144efc949db75716ec4d2db11e9347065c8c085e07cd2'
PY
"$TOOLS/apksigner" verify --print-certs "$WORK/Hail-v1.13.31.apk" > "$WORK/previous-cert.txt"
test "$(sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p' "$WORK/previous-cert.txt")" = "$FP"
echo "Android signature, prior public certificate, ZIP alignment, identity and APK checksum verified."
assert_main
# Create one verified draft from the pinned source; never overwrite or reuse a conflicting tag or release.
# The previously published version must still be latest; a concurrent release stops publication.
test "$(gh api "repos/$REPO/releases/latest" --jq '.tag_name')" = "v1.13.31"
test -s "release-notes/$VERSION.md"
assert_main
gh api --paginate --slurp "repos/$REPO/releases?per_page=100" > "$WORK/releases.json"
jq -e --arg tag "$TAG" '[.[][] | select(.tag_name==$tag)] | length==0' "$WORK/releases.json" >/dev/null
if git ls-remote --exit-code --tags origin "refs/tags/$TAG" >/dev/null; then echo 'Tag already exists; refusing replacement.' >&2; exit 1; else test "$?" -eq 2; fi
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
check_release draft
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
printf 'Verified Hail %s (69) public assets.\nSource SHA: %s\nAPK SHA-256: %s\nSigner SHA-256: %s\n' "$VERSION" "$SOURCE_SHA" "$SIGNED_SHA" "$FP" >> "$GITHUB_STEP_SUMMARY"
