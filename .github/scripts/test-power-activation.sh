#!/usr/bin/env bash
set -euo pipefail

# Dedicated emulator. Real app detection, Shizuku, settings and Battery Saver; ASUS hardware is not present.
if [[ ${GITHUB_ACTIONS:-} != true ]] || ! grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$(adb shell getprop)"; then
    echo "This test requires a disposable GitHub Actions emulator." >&2; exit 1
fi
report=app/build/outputs/androidTest-results/power-activation
mkdir -p "$report"
fixture="$(mktemp -d)"
trap 'rm -rf "$fixture"' EXIT
bash .github/scripts/install-candidate-apks.sh "$report"
bash .github/scripts/install-network-fixture.sh
shizuku_apk="$fixture/shizuku.apk"
curl --fail --location --silent --show-error --retry 3 -o "$shizuku_apk" \
    https://github.com/RikkaApps/Shizuku/releases/download/v13.6.0/shizuku-v13.6.0.r1086.2650830c-release.apk
echo "6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f  $shizuku_apk" | sha256sum -c -
adb install --no-incremental --no-streaming "$shizuku_apk"
shizuku_dir="$(adb shell pm path moe.shizuku.privileged.api | tr -d '\r' | sed -n 's|^package:\(.*\)/base.apk$|\1|p')"
test -n "$shizuku_dir"
adb shell "$shizuku_dir/lib/x86_64/libshizuku.so"
sleep 3

rc=0
timeout 6m adb shell am instrument -w -r \
    -e class com.aistra.hail.rog.power.PowerActivationTest \
    -e hailCiFixtures true \
    com.aistra.hail.debug.test/androidx.test.runner.AndroidJUnitRunner \
    2>&1 | tr -d '\r' | tee "$report/runner.txt" || rc=$?
timeout 12s adb logcat -b main -b system -b crash -d -t 8000 > "$report/device.log" || true
grep HailPowerActivation "$report/device.log" || true
grep -qx 'OK (1 test)' "$report/runner.txt" || { echo "Power activation did not pass." >&2; exit 1; }
exit "$rc"
