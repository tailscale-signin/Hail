#!/usr/bin/env bash
set -euo pipefail
umask 077
REPO=tailscale-signin/Hail
BRANCH=refs/heads/release/offline-resume-v1.13.13
SOURCE_SHA=a15930d5b0c0d5da6ec12c24aec73aeb4418ac22
RUN=46809112679
ARTIFACT=15570292209
VERSION=1.13.13
TAG=v1.13.13
APK=Hail-v1.13.13.apk
FP=7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e
ZIP_SHA=6045149ba6ffb04566f3941fbd95a7d3c7f814104ac4f8f5a8c1d1ecb2104a60
UNSIGNED_SHA=6d7a81a9c2b60c7487650c3028cf337190cfa7c16c143aae20a014cf70167882
SIGNED_SHA=2e4f18571b2696d3d141803e44549882088c2f00b1dc53fa66882b954454d7b0
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
test "$GITHUB_REPOSITORY" = "$REPO"
test "$GITHUB_REF" = "$BRANCH"
test "$(git rev-parse HEAD^)" = "$SOURCE_SHA"
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
assert_main() {
    test "$(gh api "repos/$REPO/git/ref/heads/main" --jq '.object.sha')" = "$SOURCE_SHA"
}
assert_main
gh api "repos/$REPO/actions/runs/$RUN" > "$WORK/source-run.json"
jq -e --arg sha "$SOURCE_SHA" '.head_sha == $sha and .head_branch == "main" and .event == "push" and .status == "completed" and .conclusion == "success" and .run_attempt == 1' "$WORK/source-run.json" > /dev/null
gh api --paginate --slurp "repos/$REPO/actions/runs/$RUN/attempts/1/jobs?per_page=100" > "$WORK/jobs.json"
python3 - "$WORK/jobs.json" <<'PY'
import json,sys
pages=json.load(open(sys.argv[1]))
jobs=[j for p in pages for j in p['jobs']]
required={'build_candidate','verify','verify_shortcut_controls','verify_shortcut_icon_api_29','verify_shortcut_icon_api_30','verify_shortcuts','verify_nova','verify_firewall_migration','release_readiness'}
for name in sorted(required):
    m=[j for j in jobs if j['name']==name]
    assert len(m)==1 and m[0]['status']=='completed' and m[0]['conclusion']=='success',name
print("Verified all eight original CI gates and release readiness.")
PY
gh api "repos/$REPO/actions/artifacts/$ARTIFACT" > "$WORK/artifact.json"
jq -e --arg digest "sha256:$ZIP_SHA" --arg sha "$SOURCE_SHA" --argjson run "$RUN" '.name == "Hail-unsigned-release" and .expired == false and .digest == $digest and .workflow_run.id == $run and .workflow_run.head_sha == $sha' "$WORK/artifact.json" >/dev/null
gh api "repos/$REPO/actions/artifacts/$ARTIFACT/zip" > "$WORK/artifact.zip"
printf '%s  %s\n' "$ZIP_SHA" "$WORK/artifact.zip" | sha256sum -c -
mkdir "$WORK/unsigned" "$WORK/signed" "$WORK/draft-check" "$WORK/public-check"
unzip -q "$WORK/artifact.zip" -d "$WORK/unsigned"
(cd "$WORK/unsigned" && sha256sum -c SHA256SUMS)
printf '%s  %s\n' "$UNSIGNED_SHA" "$WORK/unsigned/$APK" | sha256sum -c -
jq -e --arg version "$VERSION" --arg apk "$APK" '.applicationId == "com.aistra.hail" and (.elements|length) == 1 and .elements[0].versionCode == 50 and .elements[0].versionName == $version and .elements[0].outputFile == $apk' "$WORK/unsigned/output-metadata.json" >/dev/null
python3 "$SCRIPT_DIR/reconstruct_signed_apk.py" "$WORK/unsigned/$APK" "$SCRIPT_DIR/detached-signatures.json" "$WORK/signed/$APK"
printf '%s  %s\n' "$SIGNED_SHA" "$APK" > "$WORK/signed/$APK.sha256"
(cd "$WORK/signed" && sha256sum -c "$APK.sha256")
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
    test "$(printf '%s\n' "$certs" | wc -l)" -eq 1
    test "$certs" = "$FP"
    "$TOOLS/zipalign" -c -P 16 4 "$path"
    "$TOOLS/aapt2" dump badging "$path" > "$report.badging"
    python3 - "$report.badging" <<'PY'
import sys,re
line=open(sys.argv[1]).readline()
assert line.startswith('package:'),line
v=dict(re.findall(r"(\w+)='([^']*)'",line))
assert v['name']=='com.aistra.hail' and v['versionCode']=='50' and v['versionName']=='1.13.13',v
PY
}
verify_signed "$WORK/signed/$APK" "$WORK/signed-cert.txt"
# Verify the actual previous public release, not just a remembered fingerprint.
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.12/Hail-v1.13.12.apk" -o "$WORK/Hail-v1.13.12.apk"
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.12/Hail-v1.13.12.apk.sha256" -o "$WORK/previous.sha256"
python3 - "$WORK" <<'PY'
import hashlib,pathlib,sys
p=pathlib.Path(sys.argv[1])
assert hashlib.sha256((p/'Hail-v1.13.12.apk').read_bytes()).hexdigest() == (p/'previous.sha256').read_text().split()[0].lower()
PY
"$TOOLS/apksigner" verify --print-certs "$WORK/Hail-v1.13.12.apk" > "$WORK/previous-cert.txt"
test "$(sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p' "$WORK/previous-cert.txt")" = "$FP"
echo "Android signature, prior public certificate, ZIP alignment, identity and APK checksum verified."
assert_main
# Recover the exact existing draft; never recreate, overwrite or delete release assets.
ID=465851172
APK_ID=820744429
CHECKSUM_ID=820744428
CHECKSUM_SHA=0aec088775b10dbc6b8ee2cdd587ff6409c8addd05277be2fe277174cec0cece
git show "$SOURCE_SHA:release-notes/1.13.13.md" > "$WORK/release-notes.md"
verify_draft() {
    gh api "repos/$REPO/releases/$ID" > "$WORK/draft.json"
    python3 - "$WORK" "$SOURCE_SHA" "$SIGNED_SHA" "$CHECKSUM_SHA" <<'PY'
import json, pathlib, sys
w=pathlib.Path(sys.argv[1])
r=json.loads((w/"draft.json").read_text())
assert r["id"]==465851172 and r["draft"] is True and r["prerelease"] is False and r["published_at"] is None
assert r["tag_name"]=="v1.13.13" and r["name"]=="Hail 1.13.13" and r["target_commitish"]==sys.argv[2]
assert r["body"].strip()==(w/"release-notes.md").read_text().strip(), "Release notes differ"
a={x["id"]:x for x in r["assets"]}
assert set(a)=={820744429,820744428} and len(r["assets"])==2
assert a[820744429]["name"]=="Hail-v1.13.13.apk" and a[820744429]["size"]==10326258 and a[820744429]["state"]=="uploaded" and a[820744429]["digest"]=="sha256:"+sys.argv[3]
assert a[820744428]["name"]=="Hail-v1.13.13.apk.sha256" and a[820744428]["size"]==84 and a[820744428]["state"]=="uploaded" and a[820744428]["digest"]=="sha256:"+sys.argv[4]
PY
}
printf '%s  %s\n' "$CHECKSUM_SHA" "$WORK/signed/$APK.sha256" | sha256sum -c -
verify_draft
gh api -H "Accept: application/octet-stream" "repos/$REPO/releases/assets/$APK_ID" > "$WORK/draft-check/$APK"
gh api -H "Accept: application/octet-stream" "repos/$REPO/releases/assets/$CHECKSUM_ID" > "$WORK/draft-check/$APK.sha256"
(cd "$WORK/draft-check" && sha256sum -c "$APK.sha256")
cmp "$WORK/draft-check/$APK" "$WORK/signed/$APK"
cmp "$WORK/draft-check/$APK.sha256" "$WORK/signed/$APK.sha256"
verify_signed "$WORK/draft-check/$APK" "$WORK/draft-cert.txt"
assert_main
verify_draft
echo "Existing draft and both uploaded asset bytes independently verified by immutable numeric IDs."
# The tag must not resolve to a different revision, even if creation of the draft made a tag.
if git ls-remote --exit-code --tags origin "refs/tags/$TAG" > "$WORK/tag.txt"; then
    test "$(cut -f1 "$WORK/tag.txt")" = "$SOURCE_SHA"
else
    test "$?" -eq 2
fi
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
printf 'Published and independently verified Hail %s (50).\nSource SHA: %s\nAPK SHA-256: %s\nSigner SHA-256: %s\n' "$VERSION" "$SOURCE_SHA" "$SIGNED_SHA" "$FP" >> "$GITHUB_STEP_SUMMARY"
