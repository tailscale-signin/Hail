#!/usr/bin/env bash
set -euo pipefail
# Synthetic, inert SDK-shaped classes exercise the real installed-APK scanner. No real SDK runs.
if [[ ${GITHUB_ACTIONS:-} != true ]] || ! grep -Eq '\[(ro.kernel.qemu|ro.boot.qemu)\]: \[1\]' <<< "$(adb shell getprop)"; then
    echo "Tracker fixtures require the disposable GitHub Actions emulator." >&2
    exit 1
fi
tools="$ANDROID_HOME/build-tools/36.0.0"
platform="$ANDROID_HOME/platforms/android-37.2/android.jar"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
keytool -genkeypair -keystore "$work/test.p12" -storetype PKCS12 -storepass android -keypass android \
    -alias fixture -keyalg RSA -keysize 2048 -validity 2 -dname "CN=Hail Tracker CI Fixture"
for version in 1 2; do
    mkdir -p "$work/$version/src" "$work/$version/classes" "$work/$version/dex"
    if [[ "$version" == 1 ]]; then
        mkdir -p "$work/$version/src/com/google/firebase/analytics"
        cat > "$work/$version/src/com/google/firebase/analytics/FirebaseAnalytics.java" <<'JAVA'
package com.google.firebase.analytics;
public final class FirebaseAnalytics { private FirebaseAnalytics() {} }
JAVA
        component=android.app.Activity
    else
        mkdir -p "$work/$version/src/com/google/android/gms/ads"
        cat > "$work/$version/src/com/google/android/gms/ads/AdActivity.java" <<'JAVA'
package com.google.android.gms.ads;
public final class AdActivity extends android.app.Activity {}
JAVA
        component=com.google.android.gms.ads.AdActivity
    fi
    mkdir -p "$work/$version/src/com/aistra/hail/testfixture/trackers"
    cat > "$work/$version/src/com/aistra/hail/testfixture/trackers/BootReceiver.java" <<'JAVA'
package com.aistra.hail.testfixture.trackers;
public final class BootReceiver extends android.content.BroadcastReceiver {
    public void onReceive(android.content.Context context, android.content.Intent intent) {}
}
JAVA
    cat > "$work/$version/src/com/aistra/hail/testfixture/trackers/DeclaredService.java" <<'JAVA'
package com.aistra.hail.testfixture.trackers;
public final class DeclaredService extends android.app.Service {
    public android.os.IBinder onBind(android.content.Intent intent) { return null; }
}
JAVA
    mapfile -t sources < <(find "$work/$version/src" -name '*.java' -print)
    javac --release 11 -cp "$platform" -d "$work/$version/classes" "${sources[@]}"
    mapfile -t classes < <(find "$work/$version/classes" -name '*.class' -print)
    "$tools/d8" --lib "$platform" --min-api 23 --output "$work/$version/dex" "${classes[@]}"
    cat > "$work/$version/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.aistra.hail.testfixture.trackers" android:versionCode="$version" android:versionName="$version">
    <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="36" />
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
    <uses-permission android:name="android.permission.CAMERA" />
    <application android:label="Hail tracker fixture" android:debuggable="true">
        <activity android:name="$component" android:exported="false" />
        <receiver android:name=".BootReceiver" android:exported="true">
            <intent-filter><action android:name="android.intent.action.BOOT_COMPLETED" /></intent-filter>
        </receiver>
        <service android:name=".DeclaredService" android:exported="false" />
    </application>
</manifest>
XML
    apk="$work/hail-trackers-v$version.apk"
    "$tools/aapt2" link -I "$platform" --manifest "$work/$version/AndroidManifest.xml" -o "$apk"
    python3 - "$apk" "$work/$version/dex/classes.dex" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], 'a', compression=zipfile.ZIP_STORED) as archive:
    archive.write(sys.argv[2], 'classes.dex')
PY
    "$tools/zipalign" -f -P 16 4 "$apk" "$apk.aligned"
    mv "$apk.aligned" "$apk"
    "$tools/apksigner" sign --ks "$work/test.p12" --ks-pass pass:android --ks-key-alias fixture "$apk"
    adb push "$apk" "/data/local/tmp/hail-trackers-v$version.apk"
done
adb shell pm install -r /data/local/tmp/hail-trackers-v1.apk
