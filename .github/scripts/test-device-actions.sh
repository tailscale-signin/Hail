#!/usr/bin/env bash
set -euo pipefail

# Package fixtures and legacy app data belong on the disposable CI emulator.
if [[ ${GITHUB_ACTIONS:-} != true ]] || ! grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$(adb shell getprop)"; then
    echo "This fixture setup requires the GitHub Actions emulator." >&2
    exit 1
fi
sdk_tools="$ANDROID_HOME/build-tools/36.0.0"
fixture_dir="$(mktemp -d)"
finish_device_suite() {
    local status=$?
    trap - EXIT
    if declare -F stop_runner_events >/dev/null; then stop_runner_events; fi
    if [[ -n ${report:-} ]]; then
        timeout 10s adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification-privacy \
            "$report/privacy-ui-evidence" >/dev/null 2>&1 || true
    fi
    if [[ $status != 0 && -n ${report:-} ]]; then
        if declare -F capture_runner_state >/dev/null; then
            capture_runner_state runner-final-failure || true
        fi
        timeout 10s adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification-release \
            "$report/release-ui-evidence" >/dev/null 2>&1 || true
    fi
    if [[ -n ${firewall_echo_pid:-} ]]; then kill "$firewall_echo_pid" 2>/dev/null || true; fi
    rm -rf "$fixture_dir" || true
    exit "$status"
}
trap finish_device_suite EXIT
report=app/build/outputs/androidTest-results/connected/fixtures
mkdir -p "$report"
exec > >(tee "$report/setup.log") 2>&1
keytool -genkeypair -keystore "$fixture_dir/test.p12" -storetype PKCS12 -storepass android -keypass android -alias fixture -keyalg RSA -keysize 2048 -validity 2 -dname "CN=Hail CI Fixture"
bash .github/scripts/install-candidate-apks.sh "$report"
# Notification-control scenarios exercise Android's actual published notifications.
# Fresh installs on Android 13+ deny this runtime permission by default even while
# foreground services run. Grant only this permission on the disposable emulator.
adb shell dumpsys package com.aistra.hail.debug > "$report/notification-permission-before.txt"
adb shell pm grant com.aistra.hail.debug android.permission.POST_NOTIFICATIONS
adb shell dumpsys package com.aistra.hail.debug > "$report/notification-permission-after.txt"
adb shell 'run-as com.aistra.hail.debug mkdir -p files/v1'
adb shell -T 'run-as com.aistra.hail.debug sh -c "cat > files/v1/apps.json"' <<'JSON'
[{"package":"example.legacy.single","tag":0,"pinned":true},{"package":"example.legacy.multiple","tags":[0,-91],"whitelisted":true}]
JSON
adb shell -T 'run-as com.aistra.hail.debug sh -c "cat > files/v1/tags.json"' <<'JSON'
[{"tag":"Default","id":0},{"tag":"Legacy","id":-91}]
JSON
install_fixture() {
    local name="$1" enabled="${2:-true}" label="${3:-Hail fixture $1}"
    local home_filter="" test_only=""
    local -a install_options=(--no-incremental --no-streaming -r)
    if [[ "$name" == home ]]; then
        # Android permits shell component-state changes only for test-only apps.
        # Keep the normal package-action fixtures outside that exception.
        test_only='android:testOnly="true"'
        install_options+=(-t)
        home_filter='<activity-alias android:name=".HomeActivity" android:targetActivity="android.app.Activity" android:enabled="false" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN" /><category android:name="android.intent.category.HOME" /><category android:name="android.intent.category.DEFAULT" /></intent-filter></activity-alias>'
    fi
    cat > "$fixture_dir/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.aistra.hail.testfixture.$name" android:versionCode="1" android:versionName="1">
    <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="36" />
    <application android:hasCode="false" android:label="$label" android:enabled="$enabled" $test_only>
        <activity android:name="android.app.Activity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        $home_filter
    </application>
</manifest>
XML
    "$sdk_tools/aapt2" link -I "$ANDROID_HOME/platforms/android-37.2/android.jar" --manifest "$fixture_dir/AndroidManifest.xml" -o "$fixture_dir/$name.apk"
    "$sdk_tools/apksigner" sign --ks "$fixture_dir/test.p12" --ks-pass pass:android --ks-key-alias fixture "$fixture_dir/$name.apk"
    adb install "${install_options[@]}" "$fixture_dir/$name.apk"
}
for name in one two; do install_fixture "$name"; done
install_fixture dormant false
install_fixture home
bash .github/scripts/install-network-fixture.sh
bash .github/scripts/install-tracker-fixtures.sh
python3 .github/scripts/firewall-echo-server.py > "$report/firewall-echo.log" 2>&1 &
firewall_echo_pid=$!
# Exercise the same shell-backed Shizuku release and consent screen used on an unrooted phone.
shizuku_apk="$fixture_dir/shizuku.apk"
curl --fail --location --silent --show-error --retry 3 -o "$shizuku_apk" \
    https://github.com/RikkaApps/Shizuku/releases/download/v13.6.0/shizuku-v13.6.0.r1086.2650830c-release.apk
echo "6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f  $shizuku_apk" | sha256sum -c -
adb install --no-incremental --no-streaming "$shizuku_apk"
shizuku_dir="$(adb shell pm path moe.shizuku.privileged.api | tr -d '\r' | sed -n 's|^package:\(.*\)/base.apk$|\1|p')"
test -n "$shizuku_dir"
adb shell "$shizuku_dir/lib/x86_64/libshizuku.so"
classes=com.aistra.hail.app.DeviceFreezeTest,com.aistra.hail.ui.settings.BackupSettingsTest,com.aistra.hail.ui.settings.BulkShortcutLauncherTest,com.aistra.hail.ui.apps.SystemAppsTest,com.aistra.hail.ui.apps.AppRiskPresentationTest,com.aistra.hail.ui.FreezeFeedbackTest,com.aistra.hail.ui.home.HomeActionBusyTest,com.aistra.hail.ui.settings.DebugLogTest
# Run after the legacy import and logging checks, before launcher and firewall
# scenarios can leave an external activity or the notification shade in focus.
classes+=,com.aistra.hail.ui.WorkspaceNavigationTest
classes+=,com.aistra.hail.ui.settings.IndividualShortcutBatchTest,com.aistra.hail.utils.AppIconFilterTest,com.aistra.hail.utils.ShortcutIconProviderTest,com.aistra.hail.utils.ShortcutPinStagingTest,com.aistra.hail.utils.ShizukuCompatibilityTest,com.aistra.hail.utils.ShizukuCommandServiceTest,com.aistra.hail.utils.DisabledNetworkTest,com.aistra.hail.utils.FirewallNetworkTest,com.aistra.hail.ui.firewall.FirewallTabTest,com.aistra.hail.ui.firewall.FirewallWidgetEntryTest
classes+=,com.aistra.hail.ui.apps.RowPayloadTest,com.aistra.hail.utils.IconPackDecodingTest,com.aistra.hail.ui.firewall.FirewallTileEntryTest
classes+=,com.aistra.hail.privacy.PrivacyPermissionBoundaryTest,com.aistra.hail.privacy.PrivacyShieldIntegrationTest
classes+=,com.aistra.hail.privacy.FirewallPrivacyLaunchTest
classes+=,com.aistra.hail.privacy.PrivacySecuritySettingsTest
classes+=,com.aistra.hail.privacy.PrivacyNotificationSettingsTest
classes+=,com.aistra.hail.ui.firewall.WorkingModeMigrationTest
classes+=,com.aistra.hail.trackers.TrackerScanIntegrationTest
classes+=,com.aistra.hail.ui.apps.TrackerLabelsTest,com.aistra.hail.ui.firewall.TrackerRowTest
# Have the complete APK on the device before instrumentation starts. Keep Android's startup diagnostics on failure.
capture_runner_state() {
    local prefix="$1"
    timeout 12s adb logcat -b main -b system -b crash -d -t 4000 > "$report/$prefix.log" || true
    timeout 8s adb shell dumpsys activity instrumentation > "$report/$prefix-activity.txt" || true
    timeout 8s adb shell dumpsys activity activities > "$report/$prefix-activities.txt" || true
    timeout 8s adb shell dumpsys window windows > "$report/$prefix-windows.txt" || true
    timeout 8s adb shell ps -A > "$report/$prefix-processes.txt" || true
}
run_firewall_journal_suite() {
    # A library's instrumentation APK contains its target; it runs in a separate
    # package and uses disposable SQLite fixtures on this same emulator.
    local directory=.ci-apks/firewall-androidTest
    local journal_report=firewall/build/outputs/androidTest-results/connected/journal
    local instrumentation rc=0
    mkdir -p "$journal_report"
    (cd "$directory" && sha256sum -c SHA256SUMS)
    instrumentation=$(python3 - "$directory" <<'PY'
from pathlib import Path
import json
import sys
directory = Path(sys.argv[1])
metadata = json.loads(directory.joinpath('output-metadata.json').read_text())
assert metadata['applicationId'] == 'com.aistra.hail.firewall.test', 'Unexpected firewall test application ID'
assert len(metadata['elements']) == 1, 'Expected one firewall instrumentation APK'
filename = metadata['elements'][0]['outputFile']
assert Path(filename).name == filename and filename.endswith('.apk'), 'Invalid APK filename'
assert sorted(path.name for path in directory.glob('*.apk')) == [filename], 'APK and metadata disagree'
print(directory / filename)
PY
    )
    "$sdk_tools/apksigner" verify --print-certs "$instrumentation" > "$journal_report/instrumentation-certificate.txt"
    adb install --no-incremental --no-streaming -t "$instrumentation"
    timeout 2m adb shell am instrument -w -r \
        -e class com.aistra.hail.firewall.firewall.FirewallJournalStoreTest,com.aistra.hail.firewall.trackers.SignedCatalogScanTest,com.aistra.hail.firewall.ui.ProtectionTouchTargetTest \
        com.aistra.hail.firewall.test/androidx.test.runner.AndroidJUnitRunner \
        2>&1 | tr -d '\r' | tee "$journal_report/runner.txt" || rc=$?
    if ! python3 - "$journal_report/runner.txt" "$rc" <<'PY'
from pathlib import Path
from collections import Counter
import sys
import xml.etree.ElementTree as ET
log = Path(sys.argv[1])
expected = {('com.aistra.hail.firewall.firewall.FirewallJournalStoreTest', name) for name in (
    'migratesLegacyAndRetainsPendingRecordsAcrossReopen',
    'unchangedSaveDoesNotRewriteAndFailedTransactionRollsBackEveryRow',
    'staleWriterCannotDiscardAnotherOperationsRecoveryRecords',
    'newBootDoesNotReuseOldKernelOwnership',
    'missingOrCorruptMigratedDatabaseFailsClosedAndIsPreserved',
)}
expected |= {
    ('com.aistra.hail.firewall.trackers.SignedCatalogScanTest', 'newVerifiedCatalogCannotReuseOldScanLabels'),
    ('com.aistra.hail.firewall.ui.ProtectionTouchTargetTest', 'ruleActionsHaveSeparate48dpTargetsAtLargeFontAndInBothDirections'),
}
bundle, results = {}, {}
completions = Counter()
finished = False
for line in log.read_text().splitlines():
    if line.startswith('INSTRUMENTATION_STATUS: '):
        key, sep, value = line.removeprefix('INSTRUMENTATION_STATUS: ').partition('=')
        if sep:
            bundle[key] = value
    elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
        code = int(line.split(': ', 1)[1])
        if code != 1 and 'class' in bundle and 'test' in bundle:
            results[(bundle['class'], bundle['test'])] = code
            completions[(bundle['class'], bundle['test'])] += 1
        bundle.clear()
    elif line == 'INSTRUMENTATION_CODE: -1':
        finished = True
expected |= set(results)
suite = ET.Element('testsuite', name='Hail.FirewallJournal.Android16')
failures = 0
for cls, name in sorted(expected):
    node = ET.SubElement(suite, 'testcase', classname=cls, name=name)
    code = results.get((cls, name))
    if code != 0 or completions[(cls, name)] != 1:
        failures += 1
        message = 'No completion record' if code is None else f'Instrumentation status {code}; completions={completions[(cls, name)]}'
        ET.SubElement(node, 'failure', message=message)
        print(f'{cls}.{name}: {message}', file=sys.stderr)
if int(sys.argv[2]) != 0 or not finished:
    failures += 1
    node = ET.SubElement(suite, 'testcase', classname='AndroidJUnitRunner', name='completed')
    ET.SubElement(node, 'failure', message=f'Runner exit {sys.argv[2]}; completed={finished}')
suite.set('tests', str(len(suite)))
suite.set('failures', str(failures))
ET.ElementTree(suite).write(log.with_name('TEST-FirewallJournal.xml'), encoding='utf-8', xml_declaration=True)
if failures:
    raise SystemExit('Firewall journal instrumentation did not complete successfully.')
print(f'Verified {len(expected)} firewall journal instrumentation scenarios.')
PY
    then
        capture_runner_state firewall-journal-failure
        return 1
    fi
    adb uninstall com.aistra.hail.firewall.test
}
capture_release_failure() {
    local prefix="$1"
    capture_runner_state "$prefix"
    timeout 8s adb exec-out screencap -p > "$report/$prefix.png" || true
    timeout 8s adb shell uiautomator dump "/data/local/tmp/$prefix.xml" > "$report/$prefix-hierarchy.txt" 2>&1 || true
    timeout 8s adb pull "/data/local/tmp/$prefix.xml" "$report/$prefix.xml" >/dev/null 2>&1 || true
    timeout 8s adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification "$report/screenshots" >/dev/null 2>&1 || true
}
run_release_suite() {
    local label="$1" limit="$2"
    shift 2
    local output="$report/$label.txt" rc=0
    timeout "$limit" adb shell am instrument -w -r "$@" \
        com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$output" || rc=$?
    # Instrumentation captures the failing UI before its cleanup presses Home.
    # Collect that original state on success and failure, before any status check exits.
    timeout 8s adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification-release \
        "$report/release-ui-$label" >/dev/null 2>&1 || true
    if [[ $rc != 0 ]] || ! grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$output" ||
        ! grep -Fxq 'INSTRUMENTATION_CODE: -1' "$output"; then
        capture_release_failure "$label-failure"
        return 1
    fi
}
stop_runner_events() {
    if [[ -n ${runner_events_pid:-} ]]; then
        kill "$runner_events_pid" 2>/dev/null || true
        wait "$runner_events_pid" 2>/dev/null || true
        unset runner_events_pid
    fi
}
run_device_suite() {
    local started_at=$SECONDS
    runner_attempt=$((${runner_attempt:-0} + 1))
    # Keep every test's timestamps; the failure logcat tail only covers the last few cases.
    adb logcat -v epoch -T 1 TestRunner:I '*:S' \
        > "$report/runner-events-attempt-$runner_attempt.log" \
        2> "$report/runner-events-attempt-$runner_attempt.stderr" &
    runner_events_pid=$!
    # Android CI #246 completed 110 of 125 cases in 720s with no assertion failures.
    # Allow 18 minutes for the expanded suite and emulator timing variance. Keep
    # every individual wait, the cold-start guard, and strict result checks intact.
    local aggregate_limit_seconds=1080
    timeout "${aggregate_limit_seconds}s" adb shell am instrument -w -r -e class "$classes" -e hailCiFixtures true \
        com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner > "$report/runner.txt" &
    local pid=$!
    for _ in {1..45}; do
        if [[ -s "$report/runner.txt" ]] || ! kill -0 "$pid" 2>/dev/null; then break; fi
        sleep 1
    done
    if [[ ! -s "$report/runner.txt" ]] && kill -0 "$pid" 2>/dev/null; then
        capture_runner_state runner-startup
        adb shell am force-stop com.aistra.hail.debug
        kill "$pid" 2>/dev/null || true
        wait "$pid" || true
        stop_runner_events
        return 2
    fi
    local rc=0
    wait "$pid" || rc=$?
    stop_runner_events
    printf 'Instrumentation attempt %s: exit=%s elapsed=%ss aggregate_limit=%ss\n' \
        "$runner_attempt" "$rc" "$((SECONDS - started_at))" "$aggregate_limit_seconds" | tee "$report/runner-attempt-$runner_attempt.txt"
    cat "$report/runner.txt"
    return "$rc"
}
run_firewall_journal_suite
rc=0
run_device_suite || rc=$?
if [[ $rc == 2 && ! -s "$report/runner.txt" ]]; then
    echo "The device did not start instrumentation; retrying the cold start once."
    rc=0
    run_device_suite || rc=$?
fi
result_rc=0
# Write strict missing/failed-case XML even when the runner timed out or crashed.
python3 .github/scripts/check-device-results.py "$report/runner.txt" || result_rc=$?
if [[ $rc != 0 ]]; then
    echo "Instrumentation exited with status $rc; strict result check exited with status $result_rc."
    capture_runner_state runner-failure
    exit "$rc"
fi
adb logcat -d -s HailTiming:I > "$report/timings.txt"
adb logcat -d -s Hail:E HailSystemApp:I > "$report/system-app.log"
adb pull /sdcard/Android/data/com.aistra.hail.debug/files/verification "$report/screenshots" >/dev/null 2>&1 || true
if [[ $result_rc != 0 ]]; then exit "$result_rc"; fi
bash .github/scripts/test-firewall-engine.sh --ci-log "$report/runner.txt" --report "$report/firewall-engine"

# Dedicated fixture and separate instrumentation run: the native recovery test deliberately
# stops only the disposable emulator's Shizuku server. Restore that service before any later gate.
install_fixture recovery
install_fixture recoveryauto
recovery_rc=0
timeout 3m adb shell am instrument -w -r \
    -e class 'com.aistra.hail.app.RebootSafeRecoveryTest#nativeShortcutRecoversWhileShizukuIsStopped' \
    -e hailCiFixtures true \
    com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner > "$report/reboot-safe-recovery.txt" || recovery_rc=$?
cat "$report/reboot-safe-recovery.txt"
adb shell "$shizuku_dir/lib/x86_64/libshizuku.so"
test "$recovery_rc" = 0
python3 - "$report/reboot-safe-recovery.txt" <<'PY'
from pathlib import Path
import sys
lines = Path(sys.argv[1]).read_text().splitlines()
bundle = {}
completed = []
for line in lines:
    if line.startswith('INSTRUMENTATION_STATUS: '):
        k, _, v = line.removeprefix('INSTRUMENTATION_STATUS: ').partition('=')
        bundle[k] = v
    elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
        code = int(line.split(': ', 1)[1])
        if code != 1:
            completed.append((bundle.get('class'), bundle.get('test'), code))
        bundle.clear()
assert completed == [('com.aistra.hail.app.RebootSafeRecoveryTest',
                      'nativeShortcutRecoversWhileShizukuIsStopped', 0)], completed
assert 'INSTRUMENTATION_CODE: -1' in lines
print('Verified manual fallback and one-tap automatic native recovery with Shizuku stopped; no real-device reboot is claimed.')
PY

# Reboot the actual emulator, keeping its package state and test assistant grant.
# ADB is the virtual USB transport for test orchestration, never the recovery backend.
install_fixture recoveryboot
install_fixture recoverystop
run_release_suite "reboot-safe-prepare" 3m \
    -e class 'com.aistra.hail.app.RebootSafeColdBootTest#prepareFrozenPackages' -e hailCiFixtures true
boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
wifi_before="$(adb shell settings get global wifi_on | tr -d '\r')"
data_before="$(adb shell settings get global mobile_data | tr -d '\r')"
adb shell svc wifi disable
adb shell svc data disable
# PackageManager persists suspension asynchronously (AOSP WRITE_SETTINGS_DELAY is 10s).
# ADB reboot can cut that write short; wait for the normal persistence window, then
# use Android's orderly reboot path. Do not reapply either freeze after boot.
sleep 15
adb shell dumpsys package com.aistra.hail.testfixture.recoveryboot > "$report/reboot-safe-before-reboot-package.txt"
adb shell dumpsys package com.aistra.hail.testfixture.recoverystop > "$report/reboot-safe-before-reboot-stop.txt"
# A successful reboot can tear down adbd before svc returns its exit status.
# Record the command status but use the changed boot ID and live framework as
# the authoritative proof; a failed request that never reboots still fails.
test -n "$boot_before"
echo "Requesting orderly emulator reboot (boot ID $boot_before)"
reboot_command_rc=0
timeout 30s adb shell svc power reboot || reboot_command_rc=$?
printf 'reboot_command_rc=%s\n' "$reboot_command_rc" | tee "$report/reboot-safe-reboot-command.txt"
# ADB may briefly reconnect to the old kernel or to a new kernel whose
# system_server is not yet ready. Do not let a transient transport error
# abort the readiness loop or count a single stale readiness sample.
boot_ready=0
boot_after=""
boot_completed=""
stable_samples=0
deadline=$((SECONDS + 240))
while (( SECONDS < deadline )); do
    boot_after="$(timeout 5s adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d '\r' || true)"
    boot_completed="$(timeout 5s adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
    framework_ready=0
    if [[ -n "$boot_after" && "$boot_after" != "$boot_before" && "$boot_completed" == 1 ]]; then
        framework_ready=1
        for service in activity window package input; do
            service_status="$(timeout 5s adb shell service check "$service" 2>/dev/null | tr -d '\r' || true)"
            [[ "$service_status" == "Service $service: found" ]] || framework_ready=0
        done
        current_user="$(timeout 5s adb shell am get-current-user 2>/dev/null | tr -d '\r' || true)"
        android_path="$(timeout 5s adb shell pm path android 2>/dev/null | tr -d '\r' || true)"
        [[ "$current_user" =~ ^[0-9]+$ && "$android_path" == package:* ]] || framework_ready=0
    fi
    printf 'boot_after=%s boot_completed=%s framework_ready=%s\n' "$boot_after" "$boot_completed" "$framework_ready" \
        >> "$report/reboot-safe-boot-poll.txt"
    if [[ "$framework_ready" == 1 ]]; then
        stable_samples=$((stable_samples + 1))
        if (( stable_samples >= 2 )); then
            # These are idempotent fixture setup operations, not recovery.
            # Keep Shizuku stopped and the radios disabled throughout the test.
            if timeout 10s adb shell input keyevent KEYCODE_WAKEUP &&
                timeout 10s adb shell wm dismiss-keyguard &&
                timeout 10s adb shell input keyevent KEYCODE_MENU &&
                timeout 10s adb shell svc wifi disable &&
                timeout 10s adb shell svc data disable; then
                boot_ready=1
                break
            fi
            stable_samples=0
        fi
    else
        stable_samples=0
    fi
    sleep 2
done
printf 'boot_before=%s\nboot_after=%s\nboot_completed=%s\nframework_ready=%s\n' \
    "$boot_before" "$boot_after" "$boot_completed" "$boot_ready" | tee "$report/reboot-safe-boot-readiness.txt"
if [[ "$boot_ready" != 1 ]]; then
    echo "Android framework did not become ready after actual reboot" >&2
    exit 1
fi
test "$boot_completed" = 1
test -n "$boot_after"
test "$boot_before" != "$boot_after"
# Android's normal am instrument force-stops its target package, killing an
# accessibility service that Android just bound after boot. Observe the original
# service process before instrumentation and attach without restarting it.
# Do not start Hail, re-enable accessibility, or start Shizuku here.
cold_pid=""
for _ in {1..45}; do
    timeout 8s adb shell dumpsys accessibility > "$report/reboot-safe-before-instrument-accessibility.txt" || true
    cold_pid="$(timeout 5s adb shell pidof com.aistra.hail.debug 2>/dev/null | tr -d '\r' || true)"
    if [[ "$cold_pid" =~ ^[0-9]+$ ]] &&
        sed -n '/Bound services:/,/Enabled services:/p' "$report/reboot-safe-before-instrument-accessibility.txt" |
            grep -Eq 'Bound services:[[:space:]]*\{[^}]'; then
        break
    fi
    cold_pid=""
    sleep 1
done
timeout 10s adb logcat -b main -b system -b crash -d > "$report/reboot-safe-before-instrument.log" || true
if [[ ! "$cold_pid" =~ ^[0-9]+$ ]]; then
    echo "Previously authorized accessibility service did not bind naturally after reboot" >&2
    cat "$report/reboot-safe-before-instrument-accessibility.txt"
    exit 1
fi
printf 'post_reboot_pid=%s\n' "$cold_pid" | tee "$report/reboot-safe-cold-process.txt"
# No restart is essential: the test must see the same naturally boot-bound service.
cold_rc=0
run_release_suite "reboot-safe-cold-boot" 3m --no-restart \
    -e class 'com.aistra.hail.app.RebootSafeColdBootTest#recoverAfterReboot' -e hailCiFixtures true \
    -e hailColdBootPid "$cold_pid" || cold_rc=$?
timeout 10s adb logcat -b main -b system -b crash -d > "$report/reboot-safe-after-instrument.log" || true
[[ "$wifi_before" == 1 ]] && adb shell svc wifi enable || true
[[ "$data_before" == 1 ]] && adb shell svc data enable || true
adb shell "$shizuku_dir/lib/x86_64/libshizuku.so"
test "$cold_rc" = 0
echo "Verified emulator reboot, persistent freeze state, offline one-tap recovery and explicit force-stop recovery" | tee "$report/reboot-safe-cold-boot-proof.txt"

bash .github/scripts/test-shortcut-staging.sh "$report"

pull_trace() {
    local sample="$1" destination="$2" path
    for _ in {1..15}; do
        path=$(adb shell "find /storage/emulated/0 -type f -name 'Hail-trace-$sample.jsonl*' 2>/dev/null" | tr -d '\r' | head -n 1) || true
        if [[ -n $path ]] && adb pull "$path" "$destination" >/dev/null && [[ -s $destination ]]; then return 0; fi
        sleep 1
    done
    return 1
}

# Compare the official release and the optimized fork in the same user on the same disposable Android image.
upstream="$fixture_dir/upstream.apk"
curl --fail --location --silent --show-error --retry 3 -o "$upstream" \
    https://github.com/aistra0528/Hail/releases/download/v1.11.0/Hail-v1.11.0.apk
echo "3be0c4a210b0472198ea3b675fcbd5720fa16288dcff119557644ea947003236  $upstream" | sha256sum -c -
"$sdk_tools/apksigner" verify "$upstream"
release_dir=.ci-apks/release
(cd "$release_dir" && sha256sum -c SHA256SUMS)
release_version=$(jq -er '.elements[0].versionName' "$release_dir/output-metadata.json")
release_code=$(jq -er '.elements[0].versionCode' "$release_dir/output-metadata.json")
release_apk="$release_dir/$(jq -r '.elements[0].outputFile' "$release_dir/output-metadata.json")"
"$sdk_tools/apksigner" sign --ks "$fixture_dir/test.p12" --ks-pass pass:android --ks-key-alias fixture --out "$fixture_dir/fork.apk" "$release_apk"
build_previous() {
    local sha="$1" version="$2" name="$3" work="$fixture_dir/previous-src"
    git fetch --depth=1 origin "$sha"
    git worktree add --detach "$work" "$sha"
    (cd "$work" && ./gradlew :app:assembleRelease)
    local apk="$work/app/build/outputs/apk/release/Hail-v$version.apk"
    "$sdk_tools/apksigner" sign --ks "$fixture_dir/test.p12" --ks-pass pass:android --ks-key-alias fixture --out "$fixture_dir/$name.apk" "$apk"
    git worktree remove --force "$work"
}
build_previous c6608891e5f1a2719e57e51db3645e7c701a2c29 1.13.2 legacy
build_previous 6a978311499cbabb0655e6cfed2e5328c5aed7ad 1.13.3 baseline

# The same app list, emulator and authorized shell service are used on both sides of an in-place update.
for name in bench{1..12}; do install_fixture "$name"; done
for distribution in baseline current; do
    apk=baseline
    if [[ $distribution == current ]]; then apk=fork; fi
    adb install --no-incremental --no-streaming -r "$fixture_dir/$apk.apk"
    run_release_suite "benchmark-$distribution" 5m \
        -e class 'com.aistra.hail.ui.apps.ReleaseSystemAppsTest#measuresBulkDisableAndEnableOnInstalledFixtures' \
        -e hailBulkBenchmark true -e distribution "$distribution"
    pull_trace "benchmark-$distribution" "$report/benchmark-$distribution.jsonl"
done

python3 .github/scripts/check-bulk-performance.py "$report" "$release_version" "$release_code" | tee "$report/bulk-performance.txt"

for server in shell root; do
    uid=2000
    if [[ $server == root ]]; then
        adb root
        adb wait-for-device
        test "$(adb shell id -u | tr -d '\r')" = 0
        adb shell "$shizuku_dir/lib/x86_64/libshizuku.so"
        uid=0
    fi
    actual_uid=""
    for attempt in {1..30}; do
        pid="$(adb shell pidof shizuku_server | tr -d '\r' || true)"
        if [[ $pid =~ ^[0-9]+$ ]]; then
            actual_uid="$(adb shell "cat /proc/$pid/status" | tr -d '\r' | awk '/^Uid:/ {print $2}')"
            if [[ $actual_uid == "$uid" ]]; then break; fi
        fi
        sleep 1
    done
    test "$actual_uid" = "$uid"
    distributions=(upstream fork)
    if [[ $server == root ]]; then distributions=(upstream legacy fork); fi
    for distribution in "${distributions[@]}"; do
        if [[ $server == root && $distribution == fork ]]; then
            adb install --no-incremental --no-streaming -r "$fixture_dir/fork.apk"
        else
            if adb shell pm path com.aistra.hail | tr -d '\r' | grep -q '^package:'; then adb uninstall com.aistra.hail; fi
            adb install --no-incremental --no-streaming "$fixture_dir/$distribution.apk"
        fi
        run_release_suite "parity-$distribution-$server" 4m \
            -e class 'com.aistra.hail.ui.apps.ReleaseSystemAppsTest#freezesAndThawsFromHome' \
            -e hailReleaseParity true -e server "$server" -e distribution "$distribution" \
            -e releaseVersion "$release_version" -e releaseCode "$release_code"
        adb logcat -d -s Hail:E HailParity:I | tail -n 90 > "$report/backend-$distribution-$server.log"
        if [[ $distribution == fork ]]; then
            pull_trace "$server" "$report/decision-$server.jsonl"
            python3 .github/scripts/check-decision-log.py "$report/decision-$server.jsonl" "$server" "$release_version" "$release_code"
        fi
        grep 'HailParity.*Android verified' "$report/backend-$distribution-$server.log" | tail -n 1 >> "$report/parity.log"
    done
done
