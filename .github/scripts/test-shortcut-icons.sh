#!/usr/bin/env bash
set -euo pipefail

# This test installs a candidate and changes the display only on a disposable CI emulator.
api="${1:?Expected Android API level (29 or 30)}"
[[ $api == 29 || $api == 30 ]]
[[ ${GITHUB_ACTIONS:-} == true ]]
serial=$(timeout 10s adb get-serialno | tr -d '\r')
properties=$(timeout 10s adb shell getprop)
[[ $serial == emulator-* ]]
grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$properties"
test "$(timeout 10s adb shell getprop ro.build.version.sdk | tr -d '\r')" = "$api"
test "$(timeout 10s adb shell getprop ro.product.cpu.abi | tr -d '\r')" = x86_64
test "$(timeout 10s adb shell am get-current-user | tr -d '\r')" = 0

report="app/build/outputs/androidTest-results/shortcut-icons-api-$api"
mkdir -p "$report"
exec > >(tee "$report/setup.log") 2>&1
printf '%s\n' "$properties" > "$report/device-properties.txt"
launcher_component=$(timeout 10s adb shell cmd package resolve-activity --brief --user 0 \
    -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | awk '/\// { home=$0 } END { print home }')
[[ $launcher_component == com.android.launcher3/* ]]
printf '%s\n' "$launcher_component" > "$report/resolved-home.txt"

capture_evidence() {
    timeout 10s adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification \
        "$report/app-evidence" >/dev/null 2>&1 || true
    timeout 10s adb logcat -b main -b system -b crash -d -t 2500 > "$report/logcat.txt" || true
    timeout 8s adb shell dumpsys activity activities > "$report/activities.txt" || true
    timeout 8s adb shell dumpsys shortcut > "$report/shortcuts.txt" || true
    timeout 8s adb shell dumpsys uri_grants > "$report/uri-grants.txt" || true
    timeout 8s adb shell run-as com.aistra.hail.debug ls -l files/shortcut-icons \
        > "$report/icon-files.txt" 2>&1 || true
    timeout 8s adb exec-out screencap -p > "$report/screen.png" || true
    timeout 8s adb shell uiautomator dump /data/local/tmp/hail-shortcut-icons.xml \
        > "$report/hierarchy-command.txt" 2>&1 || true
    timeout 8s adb pull /data/local/tmp/hail-shortcut-icons.xml "$report/hierarchy.xml" >/dev/null 2>&1 || true
}
finish() {
    local status=$?
    trap - EXIT
    capture_evidence
    exit "$status"
}
trap finish EXIT

timeout 10s adb shell wm size 320x640
timeout 10s adb shell wm density 160
timeout 2m bash .github/scripts/install-candidate-apks.sh "$report"
timeout 10s adb shell input keyevent KEYCODE_WAKEUP
timeout 10s adb shell wm dismiss-keyguard
timeout 15s adb shell am start -W --user 0 -a android.intent.action.MAIN \
    -c android.intent.category.HOME -n "$launcher_component"
timeout 10s adb logcat -c

method=com.aistra.hail.utils.ShortcutIconProviderTest\#pinsAndLoadsIconsAcrossAndroid29And30
status=0
timeout -k 10s 4m adb shell am instrument -w -r -e class "$method" -e hailCiFixtures true \
    com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner \
    > "$report/runner.raw.txt" 2>&1 || status=$?
tr -d '\r' < "$report/runner.raw.txt" > "$report/runner.txt"
cat "$report/runner.txt"
if [[ $status != 0 ]]; then exit "$status"; fi

python3 - "$report" "$api" <<'PY'
from pathlib import Path
import json
import sys
import xml.etree.ElementTree as ET

folder, api = Path(sys.argv[1]), int(sys.argv[2])
expected = ('com.aistra.hail.utils.ShortcutIconProviderTest',
            'pinsAndLoadsIconsAcrossAndroid29And30')
bundle, records, completed = {}, [], []
text = folder.joinpath('runner.txt').read_text()
for line in text.splitlines():
    if line.startswith('INSTRUMENTATION_STATUS: '):
        key, separator, value = line.removeprefix('INSTRUMENTATION_STATUS: ').partition('=')
        if separator:
            bundle[key] = value
    elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
        records.append((bundle.get('class'), bundle.get('test'), int(line.split(': ', 1)[1])))
        bundle.clear()
    elif line.startswith('INSTRUMENTATION_CODE: '):
        completed.append(int(line.split(': ', 1)[1]))
passed = (records == [(*expected, 1), (*expected, 0)] and completed == [-1]
          and 'INSTRUMENTATION_FAILED:' not in text and 'INSTRUMENTATION_ABORTED:' not in text)
folder.joinpath('result.json').write_text(json.dumps(dict(
    apiLevel=api, testClass=expected[0], testMethod=expected[1], passed=passed,
    statusRecords=records, instrumentationCodes=completed), indent=2) + '\n')
suite = ET.Element('testsuite', name=f'Hail.ShortcutIcons.API{api}',
                   tests='1', failures='0' if passed else '1')
case = ET.SubElement(suite, 'testcase', classname=expected[0], name=expected[1])
if not passed:
    ET.SubElement(case, 'failure', message='Missing or unsuccessful exact test completion').text = text
ET.ElementTree(suite).write(folder / 'TEST-shortcut-icons.xml', encoding='utf-8', xml_declaration=True)
if not passed:
    raise SystemExit(f'API {api} did not complete the requested shortcut icon test successfully.')
print(f'API {api}: actual shortcut pin and icon loading passed.')
PY
