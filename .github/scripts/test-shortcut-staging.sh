#!/usr/bin/env bash
set -euo pipefail

# This recovery check force-stops only the installed debug candidate on its
# explicitly opted-in, disposable Android 16 CI emulator.
[[ ${GITHUB_ACTIONS:-} == true ]]
serial=$(timeout 10s adb get-serialno | tr -d '\r')
properties=$(timeout 10s adb shell getprop)
[[ $serial == emulator-* ]]
grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$properties"
test "$(timeout 10s adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36
test "$(timeout 10s adb shell am get-current-user | tr -d '\r')" = 0

report="${1:?Expected the parent device-report directory}/staging-restart"
mkdir -p "$report"
exec > >(tee "$report/setup.log") 2>&1
printf '%s\n' "$properties" > "$report/device-properties.txt"
launcher_component=$(timeout 10s adb shell cmd package resolve-activity --brief --user 0 \
    -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | awk '/\// { home=$0 } END { print home }')
[[ $launcher_component == com.android.launcher3/* ]]
printf '%s\n' "$launcher_component" > "$report/resolved-home.txt"

capture_evidence() {
    timeout 10s adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification/staging-restart \
        "$report/app-evidence" >/dev/null 2>&1 || true
    timeout 10s adb logcat -b main -b system -b crash -d -t 2500 > "$report/logcat.txt" || true
    timeout 8s adb shell dumpsys activity activities > "$report/activities.txt" || true
    timeout 8s adb shell dumpsys shortcut > "$report/shortcuts.txt" || true
    timeout 8s adb exec-out screencap -p > "$report/screen.png" || true
}
finish() {
    local status=$?
    trap - EXIT
    capture_evidence
    exit "$status"
}
trap finish EXIT

test_class=com.aistra.hail.utils.ShortcutPinStagingRestartTest
run_phase() {
    local phase="$1" method="$2" status=0
    timeout -k 10s 3m adb shell am instrument -w -r \
        -e class "$test_class#$method" -e hailCiFixtures true -e hailStagingRestart true \
        com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner \
        > "$report/$phase.raw.txt" 2>&1 || status=$?
    tr -d '\r' < "$report/$phase.raw.txt" > "$report/$phase.txt"
    cat "$report/$phase.txt"
    if [[ $status != 0 ]]; then return "$status"; fi
    python3 - "$report/$phase.txt" "$test_class" "$method" <<'PY'
from pathlib import Path
import sys

path, test_class, method = sys.argv[1:]
text = Path(path).read_text()
bundle, records, completed = {}, [], []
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
if (records != [(test_class, method, 1), (test_class, method, 0)] or completed != [-1]
        or 'INSTRUMENTATION_FAILED:' in text or 'INSTRUMENTATION_ABORTED:' in text):
    raise SystemExit(f'Missing or unsuccessful exact restart phase: {method}')
PY
}

run_phase prepare preparePendingPinWithFullDynamicQuota
timeout 10s adb shell am force-stop --user 0 com.aistra.hail.debug
remaining=$(timeout 8s adb shell pidof com.aistra.hail.debug | tr -d '\r' || true)
test -z "$remaining"
printf 'Target force-stopped; no remaining debug application PID.\n' > "$report/process-stop.txt"
run_phase recover recoverPendingPinAfterProcessRestart

# Pull once before validation; the EXIT handler retains diagnostics on failures.
timeout 10s adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification/staging-restart \
    "$report/validated-evidence" >/dev/null
python3 - "$report" <<'PY'
from pathlib import Path
import json
import sys
import xml.etree.ElementTree as ET

folder = Path(sys.argv[1])
before = json.loads((folder / 'validated-evidence/before.json').read_text())
after = json.loads((folder / 'validated-evidence/after.json').read_text())
for record in (before, after):
    assert type(record['schemaVersion']) is int and record['schemaVersion'] == 1
    assert type(record['processId']) is int and record['processId'] > 0
    assert isinstance(record['stagedId'], str) and record['stagedId']
assert before['phase'] == 'prepared' and before['journalPresent'] is True
assert after['phase'] == 'recovered'
assert type(after['previousProcessId']) is int and after['previousProcessId'] == before['processId']
assert after['processId'] != before['processId'], 'Recovery must run in a different app process'
assert after['stagedId'] == before['stagedId']
assert type(before['originalDynamicCount']) is int and before['originalDynamicCount'] > 0
assert type(after['restoredDynamicCount']) is int
assert after['restoredDynamicCount'] == before['originalDynamicCount']
for field in ('metadataRestored', 'iconPixelsRestored', 'journalRemoved'):
    assert after[field] is True, field
result = dict(passed=True, processRestartVerified=True, before=before, after=after)
(folder / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
suite = ET.Element('testsuite', name='Hail.ShortcutStaging.Restart', tests='2', failures='0')
for method in ('preparePendingPinWithFullDynamicQuota', 'recoverPendingPinAfterProcessRestart'):
    ET.SubElement(suite, 'testcase', classname='com.aistra.hail.utils.ShortcutPinStagingRestartTest', name=method)
ET.ElementTree(suite).write(folder / 'TEST-shortcut-staging-restart.xml', encoding='utf-8', xml_declaration=True)
print('Actual process restart restored the full dynamic shortcut metadata and icon pixels.')
PY
