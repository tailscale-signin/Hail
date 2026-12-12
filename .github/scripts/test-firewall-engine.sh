#!/usr/bin/env bash
set -euo pipefail

# CI reuses the completed Android 16 suite. Physical policy testing requires a
# named device, explicit opt-in, a separate debug install, and disposable fixtures.
engine_log=
engine_serial=
engine_opt_in=false
engine_report=app/build/outputs/androidTest-results/connected/firewall-engine
usage() {
    echo "Usage: $0 --ci-log LOG [--report DIRECTORY]"
    echo "       $0 --device SERIAL --allow-policy-changes [--report DIRECTORY]"
}
while (($#)); do
    case "$1" in
        --ci-log|--device|--report)
            [[ $# -ge 2 && -n $2 ]] || { usage >&2; exit 2; }
            case "$1" in
                --ci-log) engine_log=$2 ;;
                --device) engine_serial=$2 ;;
                --report) engine_report=$2 ;;
            esac
            shift 2 ;;
        --allow-policy-changes) engine_opt_in=true; shift ;;
        --help|-h) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done

if [[ -n $engine_log ]]; then
    [[ -z $engine_serial && $engine_opt_in == false ]] || { usage >&2; exit 2; }
    python3 .github/scripts/check-firewall-engine-results.py "$engine_log" --report "$engine_report"
    exit
fi
[[ -n $engine_serial && $engine_opt_in == true ]] || { usage >&2; exit 2; }
for engine_tool in adb python3 timeout; do command -v "$engine_tool" >/dev/null; done
engine_adb=(adb -s "$engine_serial")
[[ $("${engine_adb[@]}" get-state) == device ]] || { echo "The selected device is not ready." >&2; exit 1; }
engine_api=$("${engine_adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
[[ $engine_api =~ ^[0-9]+$ && $engine_api -ge 33 ]] || { echo "UID policy acceptance requires Android 13 or newer." >&2; exit 1; }
for engine_package in com.aistra.hail.debug com.aistra.hail.debug.test \
    com.aistra.hail.testfixture.network com.aistra.hail.testfixture.networkcontrol moe.shizuku.privileged.api; do
    [[ $("${engine_adb[@]}" shell pm path "$engine_package" | tr -d '\r') == package:* ]] || {
        echo "Missing $engine_package. See docs/firewall-engine-device-validation.md for setup." >&2
        exit 1
    }
done
"${engine_adb[@]}" shell run-as com.aistra.hail.debug pwd >/dev/null
[[ ! -e $engine_report/runner.txt ]] || { echo "Choose a new report directory to preserve earlier evidence." >&2; exit 1; }
mkdir -p "$engine_report"
engine_log="$engine_report/runner.txt"
python3 - "$engine_report/environment.json" "$engine_api" \
    "$("${engine_adb[@]}" shell getprop ro.product.manufacturer | tr -d '\r')" \
    "$("${engine_adb[@]}" shell getprop ro.product.model | tr -d '\r')" \
    "$("${engine_adb[@]}" shell getprop ro.build.fingerprint | tr -d '\r')" \
    "$(git rev-parse HEAD)" <<'PY'
import datetime, json, pathlib, sys
path, api, manufacturer, model, fingerprint, revision = sys.argv[1:]
pathlib.Path(path).write_text(json.dumps({
    'schemaVersion': 1, 'startedAtUtc': datetime.datetime.now(datetime.timezone.utc).isoformat(),
    'api': int(api), 'manufacturer': manufacturer, 'model': model, 'buildFingerprint': fingerprint,
    'sourceRevision': revision, 'invocation': 'explicit-device-policy-test',
    'acceptanceSuite': 'physical-device',
    'physicalNetworkTrafficValidated': False, 'shizukuServerDeathValidated': False,
}, indent=2) + '\n')
PY
"${engine_adb[@]}" shell dumpsys package com.aistra.hail.debug > "$engine_report/debug-package.txt"
echo "Running ten UID policy acceptance cases on the selected device."
echo "Shared-chain fault injection is CI-only and will be recorded as not run."
echo "The debug app and two fixture packages are modified temporarily; keep the device unlocked."
echo "Allow Shizuku access for Hail Debug if Android displays its permission dialog."
engine_class=com.aistra.hail.utils.FirewallNetworkTest
engine_cases="$engine_class#partialActivationPreservesSelectionAndPendingRequests"
engine_cases+=",$engine_class#confirmedAbsentTargetIsSkippedWithoutClaimingProtectionOrLosingSelection"
engine_cases+=",$engine_class#confirmedAbsentSelectionCannotReportProtectionWithoutInstalledTargets"
engine_cases+=",$engine_class#reconciliationCompletesPendingChangesAndPreservesOtherRules"
engine_cases+=",$engine_class#foregroundWatcherRestartsAfterItsStreamStops"
engine_cases+=",$engine_class#profileTileCanEnableWithoutLettingAutomationUndoStop"
engine_cases+=",$engine_class#freezingOwnsOnlyTheAutomaticRuleAndThawPreservesManualRules"
engine_cases+=",$engine_class#focusTrackerWritesUpdateManualVerificationLedger"
engine_cases+=",$engine_class#automaticReconcileInvalidatesExternallyClearedRule"
engine_cases+=",$engine_class#automaticReconcileUnknownStateDoesNotAcquireAndHonorsExplicitRelease"
engine_status=0
timeout 10m "${engine_adb[@]}" shell am instrument -w -r -e class "$engine_cases" \
    -e hailFirewallDeviceValidation true \
    com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner \
    > "$engine_log" 2>&1 || engine_status=$?
cat "$engine_log"
timeout 10s "${engine_adb[@]}" logcat -d -s HailFirewall:V HailFirewallDaemon:V PerUidFirewall:V \
    ForegroundTaskWatcher:V ForegroundDetection:V ShizukuUserService:V \
    > "$engine_report/firewall-log.txt" 2>&1 || true
python3 .github/scripts/check-firewall-engine-results.py "$engine_log" --report "$engine_report" \
    --suite physical-device || engine_status=1
if [[ $engine_status != 0 ]]; then
    echo "Device acceptance failed or was interrupted. Follow the cleanup steps in the validation guide." >&2
fi
exit "$engine_status"
