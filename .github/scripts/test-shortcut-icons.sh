#!/usr/bin/env bash
set -euo pipefail

# This test installs a candidate and changes the display only on a disposable CI emulator.
api="${1:?Expected Android API level (29 or 30)}"
[[ $api == 29 || $api == 30 ]]
[[ ${GITHUB_ACTIONS:-} == true ]]
report="app/build/outputs/androidTest-results/shortcut-icons-api-$api"
mkdir -p "$report"
exec > >(tee "$report/setup.log") 2>&1
trap 'echo "Shortcut icon setup failed at line $LINENO: $BASH_COMMAND" >&2' ERR

# boot_completed can precede user and package-manager readiness, especially on API 29.
# Retry only read-only admission, never installation or the instrumentation test.
serial=$(timeout 10s adb get-serialno | tr -d '\r')
[[ $serial == emulator-* ]]
properties=$(timeout 10s adb shell getprop)
printf '%s\n' "$properties" > "$report/device-properties.txt"
grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$properties"
test "$(timeout 10s adb shell getprop ro.build.version.sdk | tr -d '\r')" = "$api"
test "$(timeout 10s adb shell getprop ro.product.cpu.abi | tr -d '\r')" = x86_64
launcher_component=""
for attempt in $(seq 1 30); do
    current_user=$(timeout 10s adb shell am get-current-user | tr -d '\r') || current_user=""
    launcher_component=$(timeout 10s adb shell cmd package resolve-activity --brief --user 0 \
        -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | awk '/\// { home=$0 } END { print home }') || launcher_component=""
    printf 'Admission attempt %s: user=%s home=%s\n' "$attempt" "$current_user" "$launcher_component"
    if [[ $current_user == 0 && $launcher_component == com.android.launcher3/* ]]; then break; fi
    sleep 2
done
[[ $current_user == 0 ]]
[[ $launcher_component == com.android.launcher3/* ]]
printf '%s\n' "$launcher_component" > "$report/resolved-home.txt"

collect_icon_evidence() {
    local outcome=0 name destination
    mkdir -p "$report/app-evidence/verification" || return 1
    for name in shortcut-icon-before-approval.xml shortcut-icon-compatibility.json \
        shortcut-icon-native-workspace.png shortcut-icon-native.png shortcut-icon-native-pixels.json; do
        destination="$report/app-evidence/verification/$name"
        if timeout 10s adb exec-out run-as com.aistra.hail.debug cat \
            "files/verification-shortcut-icons/$name" > "$destination.partial" 2> "$destination.stderr" \
            && [[ -s $destination.partial ]]; then
            mv "$destination.partial" "$destination" || outcome=1
        else
            outcome=1
        fi
    done
    return "$outcome"
}

capture_evidence() {
    collect_icon_evidence || true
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

evidence_status=0
collect_icon_evidence || evidence_status=$?

python3 - "$report" "$api" "$evidence_status" <<'PY'
from pathlib import Path
import json
import re
import struct
import sys
import xml.etree.ElementTree as ET

folder, api, collection_status = Path(sys.argv[1]), int(sys.argv[2]), int(sys.argv[3])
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
instrumentation_passed = (records == [(*expected, 1), (*expected, 0)] and completed == [-1]
                         and 'INSTRUMENTATION_FAILED:' not in text and 'INSTRUMENTATION_ABORTED:' not in text)

def require(condition, message):
    if not condition:
        raise ValueError(message)

def png_size(path):
    data = path.read_bytes()
    require(24 <= len(data) <= 8 * 1024 * 1024, f'Unexpected PNG size: {path.name}')
    require(data[:8] == b'\x89PNG\r\n\x1a\n' and data[12:16] == b'IHDR',
            f'Missing PNG image: {path.name}')
    return struct.unpack('>II', data[16:24])

evidence_error = None
try:
    require(collection_status == 0, 'Required private icon evidence could not be collected')
    evidence_folder = folder / 'app-evidence/verification'
    evidence = json.loads((evidence_folder / 'shortcut-icon-compatibility.json').read_text())
    require(evidence['androidSdk'] == api and evidence['launcherPackage'] == 'com.android.launcher3',
            'Evidence identifies a different Android version or launcher')
    require(re.fullmatch(r'icon-compat-\d+', evidence['shortcutId']) is not None,
            'Evidence identifies a different native shortcut')
    require(type(evidence['iconType']) is int and evidence['iconType'] == (1 if api == 29 else 4),
            'Evidence used the wrong bitmap/URI path')
    native = evidence['nativeWorkspacePixels']
    pixels = json.loads((evidence_folder / 'shortcut-icon-native-pixels.json').read_text())
    require(native.get('verified') is True and pixels.get('verified', True) is True
            and native == dict(pixels, verified=True), 'Native pixel evidence does not match the final result')
    require(native['cropFile'] == 'shortcut-icon-native.png'
            and native['firstColor'] == '#FF00FF' and native['secondColor'] == '#80FF00',
            'Native evidence identifies a different image or fixture colors')
    workspace_size = png_size(evidence_folder / 'shortcut-icon-native-workspace.png')
    crop_size = png_size(evidence_folder / native['cropFile'])
    require(workspace_size == (320, 640), 'Workspace image does not match the configured display')
    require(crop_size == (native['width'], native['height']), 'Native crop dimensions differ')
    left, top, right, bottom = map(int, native['cropBounds'].split())
    require(0 <= left < right <= workspace_size[0] and 0 <= top < bottom <= workspace_size[1]
            and crop_size == (right - left, bottom - top), 'Native crop is outside its workspace image')
    total = crop_size[0] * crop_size[1]
    minimum = max(24, total // 50)
    require(native['minimumColorPixels'] == minimum, 'The native color threshold changed')
    for key in ('firstColorPixels', 'secondColorPixels', 'leftFirstColorPixels', 'rightSecondColorPixels'):
        require(type(native[key]) is int and minimum <= native[key] <= total,
                f'Missing expected native icon colors: {key}')
    require(native['leftFirstColorPixels'] <= native['firstColorPixels']
            and native['rightSecondColorPixels'] <= native['secondColorPixels'],
            'Native half-image color counts are inconsistent')
    hierarchy = ET.parse(evidence_folder / 'shortcut-icon-before-approval.xml')
    require(any(node.get('package') == 'com.android.launcher3'
                and node.get('text') == 'Hail icon compatibility' for node in hierarchy.iter()),
            'Approval evidence is missing the exact native shortcut label')
    if api == 29:
        require(evidence['storedIconInspection'] == 'not_available_to_android_10_shell',
                'Legacy evidence must describe its actual inspection authority')
    else:
        require(re.fullmatch(r'content://com\.aistra\.hail\.debug\.shortcut-icons/icons/[0-9a-f]{64}\.png',
                             evidence['uri']) is not None, 'Stored icon URI is not the private expected PNG')
        require(evidence['launcherReadGranted'] is True and evidence['launcherWriteGranted'] is False
                and evidence['storedPixelsMatch'] is True and evidence['readableBoundedIcon'] is True,
                'Stored URI pixels or read-only launcher grant were not verified')
        require(type(evidence['launcherUid']) is int and evidence['launcherUid'] >= 10000
                and all(type(evidence[key]) is int and 1 <= evidence[key] <= 256 for key in ('width', 'height')),
                'Stored icon dimensions or launcher UID are invalid')
except (OSError, ValueError, KeyError, TypeError, ET.ParseError) as error:
    evidence_error = str(error)

passed = instrumentation_passed and evidence_error is None
folder.joinpath('result.json').write_text(json.dumps(dict(
    apiLevel=api, testClass=expected[0], testMethod=expected[1], passed=passed,
    statusRecords=records, instrumentationCodes=completed, evidenceVerified=evidence_error is None,
    evidenceFailure=evidence_error), indent=2) + '\n')
suite = ET.Element('testsuite', name=f'Hail.ShortcutIcons.API{api}',
                   tests='1', failures='0' if passed else '1')
case = ET.SubElement(suite, 'testcase', classname=expected[0], name=expected[1])
if not passed:
    ET.SubElement(case, 'failure', message=evidence_error or 'Missing or unsuccessful exact test completion').text = text
ET.ElementTree(suite).write(folder / 'TEST-shortcut-icons.xml', encoding='utf-8', xml_declaration=True)
if not passed:
    raise SystemExit(f'API {api} did not complete shortcut icon verification: {evidence_error or "test failure"}')
print(f'API {api}: actual shortcut pin, native image pixels and retained evidence passed.')
PY
