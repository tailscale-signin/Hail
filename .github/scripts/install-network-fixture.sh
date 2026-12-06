#!/usr/bin/env bash
set -euo pipefail

# Build-only supports local compilation checks. Installation is restricted to the
# disposable CI emulator and never touches the release application's permissions.
network_mode=${1:---install}
network_output=${2:-}
if [[ "$network_mode" == --install ]]; then
    if [[ ${GITHUB_ACTIONS:-} != true ]] || ! grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$(adb shell getprop)"; then
        echo "Network fixture installation requires the GitHub Actions emulator." >&2
        exit 1
    fi
elif [[ "$network_mode" != --build-only || -z "$network_output" ]]; then
    echo "Usage: $0 [--install | --build-only OUTPUT_DIRECTORY]" >&2
    exit 2
fi

network_work=$(mktemp -d)
trap 'rm -rf "$network_work"' EXIT
network_sdk="$ANDROID_HOME/build-tools/36.0.0"
network_platform="$ANDROID_HOME/platforms/android-37.2/android.jar"
network_sources=.github/fixtures/network
mkdir -p "$network_work/classes" "$network_work/dex"
javac -encoding UTF-8 -source 8 -target 8 -classpath "$network_platform" \
    -d "$network_work/classes" "$network_sources"/*.java
"$network_sdk/d8" --min-api 23 --lib "$network_platform" --output "$network_work/dex" \
    "$network_work/classes/com/aistra/hail/testfixture/network/"*.class
keytool -genkeypair -keystore "$network_work/test.p12" -storetype PKCS12 \
    -storepass android -keypass android -alias fixture -keyalg RSA -keysize 2048 \
    -validity 2 -dname "CN=Hail Network CI Fixture"

for network_name in network networkcontrol; do
    network_launcher=""
    if [[ $network_name == network ]]; then
        network_launcher='<intent-filter><action android:name="android.intent.action.MAIN" /><category android:name="android.intent.category.LAUNCHER" /></intent-filter>'
    fi
    cat > "$network_work/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.aistra.hail.testfixture.$network_name" android:versionCode="1" android:versionName="1">
    <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="36" />
    <uses-permission android:name="android.permission.INTERNET" />
    <application android:debuggable="true" android:allowBackup="false" android:label="Hail $network_name fixture">
        <activity android:name="com.aistra.hail.testfixture.network.ProbeActivity" android:exported="true" />
        <activity android:name="com.aistra.hail.testfixture.network.FirewallProbeActivity" android:exported="true">$network_launcher</activity>
        <service android:name="com.aistra.hail.testfixture.network.FirewallProbeService" android:exported="false" android:process=":worker" />
        <service android:name="com.aistra.hail.testfixture.network.ProbeService" android:exported="true" android:process=":worker" />
        <receiver android:name="com.aistra.hail.testfixture.network.ProbeReceiver" android:exported="true" />
    </application>
</manifest>
XML
    network_apk="$network_work/$network_name-unaligned.apk"
    "$network_sdk/aapt2" link -I "$network_platform" --manifest "$network_work/AndroidManifest.xml" -o "$network_apk"
    python3 - "$network_apk" "$network_work/dex/classes.dex" <<'PY'
import sys
from zipfile import ZipFile, ZIP_STORED
with ZipFile(sys.argv[1], 'a') as apk:
    apk.write(sys.argv[2], 'classes.dex', compress_type=ZIP_STORED)
PY
    network_aligned="$network_work/$network_name.apk"
    "$network_sdk/zipalign" -P 16 4 "$network_apk" "$network_aligned"
    "$network_sdk/apksigner" sign --ks "$network_work/test.p12" --ks-pass pass:android \
        --ks-key-alias fixture "$network_aligned"
    "$network_sdk/apksigner" verify "$network_aligned"
    if [[ "$network_mode" == --install ]]; then
        adb install --no-incremental --no-streaming -r "$network_aligned"
    else
        mkdir -p "$network_output"
        cp "$network_aligned" "$network_output/$network_name.apk"
    fi
done
