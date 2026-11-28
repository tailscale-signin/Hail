#!/usr/bin/env bash
set -euo pipefail

# Clearing app/launcher data is permitted only on this disposable CI emulator.
if [[ ${GITHUB_ACTIONS:-} != true ]]; then
    echo "Shortcut control verification requires the GitHub Actions emulator." >&2
    exit 1
fi
serial=$(timeout 10s adb get-serialno | tr -d '\r')
properties=$(timeout 10s adb shell getprop)
if [[ $serial != emulator-* ]] || ! grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$properties"; then
    echo "Refusing to reset shortcut state outside a disposable emulator." >&2
    exit 1
fi
test "$(timeout 10s adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36
test "$(timeout 10s adb shell getprop ro.product.cpu.abi | tr -d '\r')" = x86_64
test "$(timeout 10s adb shell am get-current-user | tr -d '\r')" = 0

report=app/build/outputs/androidTest-results/shortcut-controls
mkdir -p "$report"
exec > >(tee "$report/setup.log") 2>&1
printf '%s\n' "$properties" > "$report/device-properties.txt"
# sys.boot_completed can precede the hand-off from Settings' FallbackHome to
# Launcher3. Observe that specific boot transition; never replace another Home
# app or accept FallbackHome as the launcher under test.
home_deadline=$((SECONDS + 30))
while :; do
    launcher_component=$(timeout 10s adb shell cmd package resolve-activity --brief --user 0 \
        -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | awk '/\// { home=$0 } END { print home }')
    printf '%s %s\n' "$SECONDS" "$launcher_component" >> "$report/home-readiness.txt"
    if [[ $launcher_component == com.android.launcher3/* ]]; then break; fi
    if [[ $launcher_component != com.android.settings/.FallbackHome || $SECONDS -ge $home_deadline ]]; then
        echo "Expected the actual default Launcher3 activity, found: $launcher_component" >&2
        exit 1
    fi
    sleep 1
done
launcher_package=${launcher_component%%/*}
printf '%s\n' "$launcher_component" > "$report/resolved-home.txt"
timeout 10s adb shell wm size 320x640
timeout 10s adb shell wm density 160
timeout 10s adb shell wm size | tr -d '\r' > "$report/display-size.txt"
timeout 10s adb shell wm density | tr -d '\r' > "$report/display-density.txt"
grep -Eq '^(Physical|Override) size: 320x640$' "$report/display-size.txt"
grep -Eq '^(Physical|Override) density: 160$' "$report/display-density.txt"

capture_evidence() {
    local folder="$1"
    mkdir -p "$folder"
    timeout 10s adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification \
        "$folder/app-evidence" >/dev/null 2>&1 || true
    timeout 10s adb logcat -b main -b system -b crash -d -t 2500 > "$folder/logcat.txt" || true
    timeout 8s adb shell dumpsys activity activities > "$folder/activities.txt" || true
    timeout 8s adb shell dumpsys accessibility > "$folder/accessibility.txt" || true
    timeout 8s adb shell dumpsys window windows > "$folder/windows.txt" || true
    timeout 8s adb shell dumpsys shortcut > "$folder/shortcuts.txt" || true
    timeout 8s adb exec-out screencap -p > "$folder/screen.png" || true
    timeout 8s adb shell uiautomator dump /data/local/tmp/hail-shortcut-controls.xml \
        > "$folder/hierarchy-command.txt" 2>&1 || true
    timeout 8s adb pull /data/local/tmp/hail-shortcut-controls.xml "$folder/hierarchy.xml" >/dev/null 2>&1 || true
}
finish() {
    local status=$?
    trap - EXIT
    if [[ $status != 0 ]]; then capture_evidence "${current_report:-$report}/runner-final-failure"; fi
    exit "$status"
}
trap finish EXIT

method=com.aistra.hail.ui.settings.IndividualShortcutBatchTest\#manualDismissReopenCancelAndApprovalPreserveDurableState
for iteration in 1 2 3; do
    current_report="$report/iteration-$iteration"
    mkdir -p "$current_report"
    # Uninstalling removes Hail's shortcut publisher records; clearing only the resolved
    # Launcher3 removes its workspace pins. Reinstalling alone would retain those pins.
    installed=$(timeout 10s adb shell pm list packages --user 0 | tr -d '\r')
    for package in com.aistra.hail.debug.test com.aistra.hail.debug; do
        if grep -Fxq "package:$package" <<< "$installed"; then
            timeout 30s adb uninstall "$package"
        fi
    done
    timeout 10s adb shell am force-stop --user 0 "$launcher_package"
    timeout 15s adb shell pm clear --user 0 "$launcher_package" | tr -d '\r' | grep -Fx Success
    timeout 10s adb shell cmd package set-home-activity --user 0 "$launcher_component"
    timeout 2m bash .github/scripts/install-candidate-apks.sh "$current_report"
    timeout 10s adb shell input keyevent KEYCODE_WAKEUP
    timeout 10s adb shell wm dismiss-keyguard
    timeout 15s adb shell am start -W --user 0 -a android.intent.action.MAIN \
        -c android.intent.category.HOME -n "$launcher_component"
    timeout 10s adb logcat -c
    status=0
    timeout -k 10s 3m adb shell am instrument -w -r -e class "$method" -e hailCiFixtures true \
        com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner \
        > "$current_report/runner.raw.txt" 2>&1 || status=$?
    tr -d '\r' < "$current_report/runner.raw.txt" > "$current_report/runner.txt"
    cat "$current_report/runner.txt"
    # Collect the test's pre-teardown failure/button-activation evidence before a later
    # iteration uninstalls the package, including evidence from successful runs.
    capture_evidence "$current_report"
    if [[ $status != 0 ]]; then exit "$status"; fi
    python3 - "$current_report" "$iteration" <<'PY'
from pathlib import Path
import json
import sys
import xml.etree.ElementTree as ET

folder, iteration = Path(sys.argv[1]), int(sys.argv[2])
expected = ('com.aistra.hail.ui.settings.IndividualShortcutBatchTest',
            'manualDismissReopenCancelAndApprovalPreserveDurableState')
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
result = dict(iteration=iteration, testClass=expected[0], testMethod=expected[1],
              passed=passed, statusRecords=records, instrumentationCodes=completed)
folder.joinpath('result.json').write_text(json.dumps(result, indent=2) + '\n')
suite = ET.Element('testsuite', name=f'Hail.ShortcutControls.Iteration{iteration}',
                   tests='1', failures='0' if passed else '1')
case = ET.SubElement(suite, 'testcase', classname=expected[0], name=expected[1])
if not passed:
    ET.SubElement(case, 'failure', message='Missing or unsuccessful exact test completion').text = text
ET.ElementTree(suite).write(folder / 'TEST-shortcut-controls.xml', encoding='utf-8', xml_declaration=True)
if not passed:
    raise SystemExit(f'Iteration {iteration} did not complete exactly the requested test successfully.')
print(f'Iteration {iteration}: exact manual shortcut control test passed.')
PY
done
echo "Verified manual shortcut controls in three clean 320x640 Launcher3 runs."
