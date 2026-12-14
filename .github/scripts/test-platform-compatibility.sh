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
python3 .github/scripts/check-platform-results.py "$report" "$actual_api" "$status" \
    .ci-dependencies/dependency-qualification.json
