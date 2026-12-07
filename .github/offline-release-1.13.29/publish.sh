#!/usr/bin/env bash
set -euo pipefail
umask 077
REPO=tailscale-signin/Hail
BRANCH=refs/heads/release/offline-signature-v1.13.29
SOURCE_SHA=f38ec8f18d0e4da715acb9b7eefc099066873cdc
RUN=47731644855
RUN_ATTEMPT=1
ARTIFACT=16023105903
VERSION=1.13.29
TAG=v1.13.29
APK=Hail-v1.13.29.apk
FP=7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e
ZIP_SHA=2d23c214d25200b75d1145f80d14badbb79206d49f0894d1deae55798810b5a6
UNSIGNED_SHA=8be3150aa16d4b89f0cd1c12ce2364cfe6bfd753aa257ee7c1b9663e6441ac1c
SIGNED_SHA=3d98dbe058301fb8ce7f45f1c13febe5acdaca205d72491038cdf3314b4fc178
SIGNED_SIZE=11105416
CHECKSUM_SHA=4e1ee59da8265e8afc48d694209769b0fddb8154980a8cd2bbc844d2457364e0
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
jq -e --arg version "$VERSION" --arg apk "$APK" '.applicationId == "com.aistra.hail" and (.elements|length) == 1 and .elements[0].versionCode == 66 and .elements[0].versionName == $version and .elements[0].outputFile == $apk' "$WORK/unsigned/output-metadata.json" >/dev/null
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
assert v['name']=='com.aistra.hail' and v['versionCode']=='66' and v['versionName']=='1.13.29',v
PY
}
verify_signed "$WORK/signed/$APK" "$WORK/signed-cert.txt"
# Verify the actual previous public release, not just a remembered fingerprint.
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.28/Hail-v1.13.28.apk" -o "$WORK/Hail-v1.13.28.apk"
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.28/Hail-v1.13.28.apk.sha256" -o "$WORK/previous.sha256"
python3 - "$WORK" <<'PY'
import hashlib,pathlib,sys
p=pathlib.Path(sys.argv[1])
assert hashlib.sha256((p/'Hail-v1.13.28.apk').read_bytes()).hexdigest() == (p/'previous.sha256').read_text().split()[0].lower()
PY
"$TOOLS/apksigner" verify --print-certs "$WORK/Hail-v1.13.28.apk" > "$WORK/previous-cert.txt"
test "$(sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p' "$WORK/previous-cert.txt")" = "$FP"
echo "Android signature, prior public certificate, ZIP alignment, identity and APK checksum verified."
assert_main
gh api --paginate --slurp "repos/$REPO/releases?per_page=100" > "$WORK/releases.json"
jq -e --arg tag "$TAG" '[.[][]|select(.tag_name==$tag)]|length==0' "$WORK/releases.json" >/dev/null
if git ls-remote --exit-code --tags origin "refs/tags/$TAG" >/dev/null; then
    echo "Existing tag: refusing to overwrite."
    exit 1
else
    test "$?" -eq 2
fi
git show "$SOURCE_SHA:release-notes/1.13.29.md" > "$WORK/release-notes.md"
assert_main
# Capture the immutable release ID directly from the create response.
# Do not rely on eventually consistent list or tag lookups after creation.
python3 - "$WORK/release-notes.md" "$WORK/create-release.json" "$TAG" "$SOURCE_SHA" "$VERSION" <<'PYCREATE'
import json, pathlib, sys
pathlib.Path(sys.argv[2]).write_text(json.dumps({
    'tag_name': sys.argv[3], 'target_commitish': sys.argv[4], 'name': 'Hail ' + sys.argv[5],
    'draft': True, 'prerelease': False, 'body': pathlib.Path(sys.argv[1]).read_text()
}))
PYCREATE
gh api --method POST "repos/$REPO/releases" --input "$WORK/create-release.json" > "$WORK/created.json"
ID="$(jq -er '.id | select(type=="number")' "$WORK/created.json")"
[[ "$ID" =~ ^[0-9]+$ ]]
jq -e --arg sha "$SOURCE_SHA" --arg tag "$TAG" '.draft == true and .target_commitish == $sha and .tag_name == $tag and (.assets|length)==0' "$WORK/created.json" >/dev/null
echo "Created draft release ID: $ID"
for name in "$APK" "$APK.sha256"; do
    # Only the signed APK and checksum are transmitted, never signing secrets.
    curl --fail-with-body --silent --show-error --request POST \
        -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" \
        -H "Content-Type: application/octet-stream" --data-binary "@$WORK/signed/$name" \
        "https://uploads.github.com/repos/$REPO/releases/$ID/assets?name=$name" > "$WORK/upload-$name.json"
    jq -e --arg n "$name" '.name==$n and .state=="uploaded" and (.id|type)=="number"' "$WORK/upload-$name.json" >/dev/null
done
APK_ID="$(jq -er '.id' "$WORK/upload-$APK.json")"
CHECKSUM_ID="$(jq -er '.id' "$WORK/upload-$APK.sha256.json")"
verify_draft() {
    gh api "repos/$REPO/releases/$ID" > "$WORK/draft.json"
    python3 - "$WORK" "$ID" "$APK_ID" "$CHECKSUM_ID" "$SOURCE_SHA" "$SIGNED_SHA" "$SIGNED_SIZE" "$CHECKSUM_SHA" <<'PY'
import json, pathlib, sys
w=pathlib.Path(sys.argv[1])
r=json.loads((w/"draft.json").read_text())
assert r["id"]==int(sys.argv[2]) and r["draft"] is True and r["prerelease"] is False and r["published_at"] is None
assert r["tag_name"]=="v1.13.29" and r["name"]=="Hail 1.13.29" and r["target_commitish"]==sys.argv[5]
assert r["body"].strip()==(w/"release-notes.md").read_text().strip()
a={x["id"]:x for x in r["assets"]}
apk, checksum=int(sys.argv[3]),int(sys.argv[4])
assert set(a)=={apk,checksum} and len(r["assets"])==2
assert a[apk]["name"]=="Hail-v1.13.29.apk" and a[apk]["size"]==int(sys.argv[7]) and a[apk]["state"]=="uploaded" and a[apk]["digest"]=="sha256:"+sys.argv[6]
assert a[checksum]["name"]=="Hail-v1.13.29.apk.sha256" and a[checksum]["size"]==84 and a[checksum]["state"]=="uploaded" and a[checksum]["digest"]=="sha256:"+sys.argv[8]
PY
}
verify_draft
gh api -H "Accept: application/octet-stream" "repos/$REPO/releases/assets/$APK_ID" > "$WORK/draft-check/$APK"
gh api -H "Accept: application/octet-stream" "repos/$REPO/releases/assets/$CHECKSUM_ID" > "$WORK/draft-check/$APK.sha256"
(cd "$WORK/draft-check" && sha256sum -c "$APK.sha256")
cmp "$WORK/draft-check/$APK" "$WORK/signed/$APK"
cmp "$WORK/draft-check/$APK.sha256" "$WORK/signed/$APK.sha256"
verify_signed "$WORK/draft-check/$APK" "$WORK/draft-cert.txt"
assert_main
verify_draft
# Reserve the exact tag before publication; draft creation may already have made it.
if git ls-remote --exit-code --tags origin "refs/tags/$TAG" > "$WORK/tag.txt"; then
    test "$(cut -f1 "$WORK/tag.txt")" = "$SOURCE_SHA"
else
    test "$?" -eq 2
    # Atomic creation refuses a concurrent publisher's tag instead of overwriting it.
    gh api --method POST "repos/$REPO/git/refs" -f ref="refs/tags/$TAG" -f sha="$SOURCE_SHA" > "$WORK/created-tag.json"
    jq -e --arg ref "refs/tags/$TAG" --arg sha "$SOURCE_SHA" '.ref == $ref and .object.type == "commit" and .object.sha == $sha' "$WORK/created-tag.json" >/dev/null
fi
gh api "repos/$REPO/git/ref/tags/$TAG" > "$WORK/reserved-tag.json"
jq -e --arg ref "refs/tags/$TAG" --arg sha "$SOURCE_SHA" '.ref == $ref and .object.type == "commit" and .object.sha == $sha' "$WORK/reserved-tag.json" >/dev/null
gh api --method PATCH "repos/$REPO/releases/$ID" -F draft=false -F prerelease=false -f make_latest=true > "$WORK/published.json"
jq -e --arg tag "$TAG" '.draft == false and .prerelease == false and .tag_name == $tag and .published_at != null' "$WORK/published.json" >/dev/null
test "$(gh api "repos/$REPO/git/ref/tags/$TAG" --jq '.object.sha')" = "$SOURCE_SHA"
# Public download without authentication, with retry for CDN propagation.
for name in "$APK" "$APK.sha256"; do
    curl --fail --silent --show-error --location --retry 6 --retry-all-errors --retry-delay 5 "https://github.com/$REPO/releases/download/$TAG/$name" -o "$WORK/public-check/$name"
done
(cd "$WORK/public-check" && sha256sum -c "$APK.sha256")
cmp "$WORK/public-check/$APK" "$WORK/signed/$APK"
cmp "$WORK/public-check/$APK.sha256" "$WORK/signed/$APK.sha256"
verify_signed "$WORK/public-check/$APK" "$WORK/public-cert.txt"
echo "Public signed Hail release verified: https://github.com/$REPO/releases/tag/$TAG"
printf 'Published and independently verified Hail %s (66).\nSource SHA: %s\nAPK SHA-256: %s\nSigner SHA-256: %s\n' "$VERSION" "$SOURCE_SHA" "$SIGNED_SHA" "$FP" >> "$GITHUB_STEP_SUMMARY"
