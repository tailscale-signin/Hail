#!/usr/bin/env bash
set -euo pipefail

# Dedicated emulator, no launcher shortcut tests or unrelated fixtures.
if [[ $(printenv GITHUB_ACTIONS || true) != true ]] || ! grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$(adb shell getprop)"; then
    echo "This test requires a disposable GitHub Actions emulator." >&2; exit 1
fi
report=app/build/outputs/androidTest-results/firewall-migration
mkdir -p "$report"
fixture="$(mktemp -d)"
trap 'rm -rf "$fixture"' EXIT
bash .github/scripts/install-candidate-apks.sh "$report"
shizuku_apk="$fixture/shizuku.apk"
curl --fail --location --silent --show-error --retry 3 -o "$shizuku_apk" \
    https://github.com/RikkaApps/Shizuku/releases/download/v13.6.0/shizuku-v13.6.0.r1086.2650830c-release.apk
echo "6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f  $shizuku_apk" | sha256sum -c -
adb install --no-incremental --no-streaming "$shizuku_apk"
shizuku_dir="$(adb shell pm path moe.shizuku.privileged.api | tr -d '\r' | sed -n 's|^package:\(.*\)/base.apk$|\1|p')"
test -n "$shizuku_dir"
adb shell "$shizuku_dir/lib/x86_64/libshizuku.so"

for method in prepareIdleLegacyVersionRecord retainsLegacyHelperWhenManualIntentIsPending migratesIdleLegacyHelperAfterFreshProcess; do
    # am instrument manages the target app lifecycle itself. Do not add a
    # redundant force-stop while Shizuku may be delivering its provider binder.
    passed=false
    for attempt in 1 2; do
        sleep 3
        prefix="$report/$method-attempt-$attempt"
        marker="HAIL_MIGRATION_${method}_${attempt}_$(date +%s%N)"
        adb shell log -t HailMigrationCI "$marker"
        echo "Migration scenario $method, attempt $attempt"
        rc=0
        timeout 120s adb shell am instrument -w -r \
            -e class "com.aistra.hail.utils.FirewallHelperMigrationTest#$method" \
            -e hailCiFixtures true \
            com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner \
            2>&1 | tr -d '\r' | tee "$prefix.txt" || rc=$?
        timeout 12s adb logcat -b main -b system -b crash -d -t 8000 > "$prefix.log" || true
        result=0
        python3 .github/scripts/check-firewall-migration-result.py "$prefix.txt" "$prefix.log" "$method" "$marker" "$rc" || result=$?
        if [[ $result == 0 ]]; then passed=true; break; fi
        timeout 8s adb shell dumpsys activity processes > "$prefix-processes.txt" || true
        timeout 8s adb shell ps -A > "$prefix-ps.txt" || true
        if [[ $result != 10 || $attempt != 1 ]]; then
            echo "Migration scenario failed or uncertain; no test replay is allowed." >&2; exit 1
        fi
        echo "Confirmed Android host crash before test start; retrying the app cold start once."
        # Only the disposable target app, never the shell-owned helper or Shizuku.
        timeout 10s adb shell am force-stop com.aistra.hail.debug
    done
    [[ "$passed" == true ]] || exit 1
done
echo "All three real Shizuku registration scenarios completed."
