#!/usr/bin/env bash
set -euo pipefail
umask 077
REPO=tailscale-signin/Hail
BRANCH=refs/heads/release/offline-resume-v1.13.11
SOURCE_SHA=0b52743a3d3dca4d454c10f0071def765fc9c47a
RUN=46651393935
ARTIFACT=15492509394
VERSION=1.13.11
TAG=v1.13.11
APK=Hail-v1.13.11.apk
FP=7a540f2191e3ab467986e728bb280323a1e549ec55f163dd6b81259572fc310e
ZIP_SHA=e28e6ad5c1752dab0f265a85e94809a05b90261d7725941b7fb62ec34f922abd
UNSIGNED_SHA=6c64e77f43f3650d1af79fe74017f0f2415325fde68bb68ba0aff4052527b5f9
SIGNED_SHA=499de019d81a4398ca90822aaced428c8b378350392cd4abf8ab55431900d652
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
jq -e --arg version "$VERSION" --arg apk "$APK" '.applicationId == "com.aistra.hail" and (.elements|length) == 1 and .elements[0].versionCode == 48 and .elements[0].versionName == $version and .elements[0].outputFile == $apk' "$WORK/unsigned/output-metadata.json" >/dev/null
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
assert v['name']=='com.aistra.hail' and v['versionCode']=='48' and v['versionName']=='1.13.11',v
PY
}
verify_signed "$WORK/signed/$APK" "$WORK/signed-cert.txt"
# Verify the actual previous public release, not just a remembered fingerprint.
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.10/Hail-v1.13.10.apk" -o "$WORK/Hail-v1.13.10.apk"
curl --fail --silent --show-error --location --retry 3 "https://github.com/$REPO/releases/download/v1.13.10/Hail-v1.13.10.apk.sha256" -o "$WORK/previous.sha256"
python3 - "$WORK" <<'PY'
import hashlib,pathlib,sys
p=pathlib.Path(sys.argv[1])
assert hashlib.sha256((p/'Hail-v1.13.10.apk').read_bytes()).hexdigest() == (p/'previous.sha256').read_text().split()[0].lower()
PY
"$TOOLS/apksigner" verify --print-certs "$WORK/Hail-v1.13.10.apk" > "$WORK/previous-cert.txt"
test "$(sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p' "$WORK/previous-cert.txt")" = "$FP"
echo "Android signature, prior public certificate, ZIP alignment, identity and APK checksum verified."
assert_main
ID=464901062
APK_ID=817780248
CHECKSUM_ID=817780249
CHECKSUM_SHA=0c97378427a9778f73158591a10fd5056a7ecf178777658b82b50e62bd31e594
gh api "repos/$REPO/releases/$ID" > "$WORK/draft.json"
git show "$SOURCE_SHA:release-notes/1.13.11.md" > "$WORK/release-notes.md"
python3 - "$WORK" "$SOURCE_SHA" "$SIGNED_SHA" "$CHECKSUM_SHA" <<'PY'
import json,pathlib,sys
w=pathlib.Path(sys.argv[1]); r=json.loads((w/"draft.json").read_text())
assert r["id"]==464901062 and r["draft"] is True and r["prerelease"] is False and r["published_at"] is None
assert r["tag_name"]=="v1.13.11" and r["name"]=="Hail 1.13.11" and r["target_commitish"]==sys.argv[2]
assert r["body"].strip()==(w/"release-notes.md").read_text().strip(), "Release notes differ"
a={x["id"]:x for x in r["assets"]}
assert set(a)=={817780248,817780249}
assert a[817780248]["name"]=="Hail-v1.13.11.apk" and a[817780248]["size"]==10323270 and a[817780248]["state"]=="uploaded" and a[817780248]["digest"]=="sha256:"+sys.argv[3]
assert a[817780249]["name"]=="Hail-v1.13.11.apk.sha256" and a[817780249]["size"]==84 and a[817780249]["state"]=="uploaded" and a[817780249]["digest"]=="sha256:"+sys.argv[4]
PY
gh api -H "Accept: application/octet-stream" "repos/$REPO/releases/assets/$APK_ID" > "$WORK/draft-check/$APK"
gh api -H "Accept: application/octet-stream" "repos/$REPO/releases/assets/$CHECKSUM_ID" > "$WORK/draft-check/$APK.sha256"
(cd "$WORK/draft-check" && sha256sum -c "$APK.sha256")
cmp "$WORK/draft-check/$APK" "$WORK/signed/$APK"
cmp "$WORK/draft-check/$APK.sha256" "$WORK/signed/$APK.sha256"
verify_signed "$WORK/draft-check/$APK" "$WORK/draft-cert.txt"
echo "Existing draft and both uploaded asset bytes verified by immutable numeric IDs."
assert_main
gh api "repos/$REPO/releases/$ID" > "$WORK/recheck.json"
jq -e --arg sha "$SOURCE_SHA" --arg s "sha256:$SIGNED_SHA" --arg c "sha256:$CHECKSUM_SHA" '.id==464901062 and .draft==true and .target_commitish==$sha and .tag_name=="v1.13.11" and (.assets|length)==2 and any(.assets[];.id==817780248 and .digest==$s) and any(.assets[];.id==817780249 and .digest==$c)' "$WORK/recheck.json" >/dev/null
if git ls-remote --exit-code --tags origin "refs/tags/$TAG" > "$WORK/tag.txt"; then
    test "$(cut -f1 "$WORK/tag.txt")" = "$SOURCE_SHA"
else
    test "$?" -eq 2
fi
gh api --method PATCH "repos/$REPO/releases/$ID" -F draft=false -F prerelease=false > "$WORK/published.json"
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
printf 'Published and independently verified Hail %s (48).\nSource SHA: %s\nAPK SHA-256: %s\nSigner SHA-256: %s\n' "$VERSION" "$SOURCE_SHA" "$SIGNED_SHA" "$FP" >> "$GITHUB_STEP_SUMMARY"
