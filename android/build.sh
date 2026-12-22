#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
bt=${BT:-${ANDROID_HOME:-}/build-tools/35.0.0}
platform=${PLATFORM:-${ANDROID_HOME:-}/platforms/android-35/android.jar}
work=$(mktemp -d)
mkdir -p "$work"/{classes,dex,tests}
compile() { java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 "$@"; }
compile -d "$work/tests" src/Probe.java test/*.java
java -ea -cp "$work/tests" app.asx.adaptercheck.ProbeTest
compile -source 8 -target 8 -Xlint:-options -bootclasspath "$platform:$bt/core-lambda-stubs.jar" -d "$work/classes" src/*.java
"$bt/d8" --min-api 23 --lib "$platform" --output "$work/dex" "$work"/classes/app/asx/adaptercheck/*.class
"$bt/aapt2" compile --dir res -o "$work/res.zip"
mkdir -p "$work/assets"
cp ../planner/index.html "$work/assets/index.html"
"$bt/aapt2" link -A "$work/assets" -I "$platform" --manifest AndroidManifest.xml -o "$work/base.apk" "$work/res.zip"
zip -qj "$work/base.apk" "$work/dex/classes.dex"
"$bt/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
key=${ASX_TEST_KEY:-$work/test.p12}
if [[ ! -e "$key" ]]; then
    keytool -genkeypair -keystore "$key" -storepass android -keypass android -alias test -keyalg RSA -keysize 2048 -validity 3650 -dname "CN=Diamond Controller Local Test"
fi
"$bt/apksigner" sign --ks "$key" --ks-pass pass:android --out Diamond-Controller.apk "$work/aligned.apk"
"$bt/apksigner" verify --verbose Diamond-Controller.apk
"$bt/aapt" dump badging Diamond-Controller.apk | head -n 16
