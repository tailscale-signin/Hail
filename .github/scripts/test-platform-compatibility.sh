#!/usr/bin/env bash
set -euo pipefail
expected_api=${1:?Expected Android API is required}
if [[ ${GITHUB_ACTIONS:-} != true ]] || ! grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$(adb shell getprop)"; then
    echo "Platform qualification requires the disposable CI emulator." >&2
    exit 1
fi
actual_api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
[[ "$actual_api" == "$expected_api" ]]
report="app/build/outputs/androidTest-results/platform-api-$actual_api"
mkdir -p "$report"
bash .github/scripts/install-candidate-apks.sh "$report"
adb shell getprop ro.build.fingerprint > "$report/firmware.txt"
classes=com.aistra.hail.utils.ShizukuCompatibilityTest
classes+=,com.aistra.hail.utils.PlatformCompatibilityTest\#mainActivityStartsAndOwnMetadataRemainsReadable
classes+=,com.aistra.hail.utils.PlatformCompatibilityTest\#installedComponentsPreservePermissionBoundary
if [[ "$actual_api" -ge 37 ]]; then
    temporary=$(mktemp -d)
    trap 'rm -rf "$temporary"' EXIT
    curl --fail --location --silent --show-error --retry 3 -o "$temporary/shizuku.apk" \
        https://github.com/RikkaApps/Shizuku/releases/download/v13.6.0/shizuku-v13.6.0.r1086.2650830c-release.apk
    echo "6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f  $temporary/shizuku.apk" | sha256sum -c -
    adb install --no-incremental --no-streaming "$temporary/shizuku.apk"
    shizuku_dir=$(adb shell pm path moe.shizuku.privileged.api | tr -d '\r' | sed -n 's|^package:\(.*\)/base.apk$|\1|p')
    test -n "$shizuku_dir"
    adb shell "$shizuku_dir/lib/x86_64/libshizuku.so"
    classes+=,com.aistra.hail.utils.PlatformCompatibilityTest\#android17AuthorizedInventoryUsesActualRuntimeReturnType
fi
status=0
timeout 4m adb shell am instrument -w -r -e class "$classes" \
    com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner \
    | tr -d '\r' | tee "$report/runner.txt" || status=$?
python3 - "$report" "$actual_api" "$status" <<'PY'
from pathlib import Path
import json, sys
root, api, process_status = Path(sys.argv[1]), int(sys.argv[2]), int(sys.argv[3])
expected = {'shizukuListenersCanBeAddedAndRemovedOnSupportedAndroidVersions',
            'mainActivityStartsAndOwnMetadataRemainsReadable', 'installedComponentsPreservePermissionBoundary'}
if api >= 37:
    expected.add('android17AuthorizedInventoryUsesActualRuntimeReturnType')
records = {name: [] for name in expected}
bundle, completions = {}, []
for line in (root / 'runner.txt').read_text().splitlines():
    if line.startswith('INSTRUMENTATION_STATUS: '):
        key, sep, value = line.removeprefix('INSTRUMENTATION_STATUS: ').partition('=')
        if sep: bundle[key] = value
    elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
        code = int(line.split(': ', 1)[1])
        if code != 1 and bundle.get('test') in records:
            records[bundle['test']].append(code)
        bundle.clear()
    elif line.startswith('INSTRUMENTATION_CODE: '):
        completions.append(int(line.split(': ', 1)[1]))
passed = process_status == 0 and completions == [-1] and all(codes == [0] for codes in records.values())
(root / 'results.json').write_text(json.dumps({'api': api, 'passed': passed, 'cases': records,
    'runnerCompletions': completions, 'apkChecksums': (root / 'candidate-apks.sha256').read_text(),
    'firmware': (root / 'firmware.txt').read_text().strip(),
    'scope': 'startup, listener library, manifest boundary; authorized inventory on API37 only'}, indent=2) + '\n')
if not passed: raise SystemExit('Platform compatibility qualification failed or did not run completely')
PY
