#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
bt=${BT:-${ANDROID_HOME:-}/build-tools/35.0.0}
platform=${PLATFORM:-${ANDROID_HOME:-}/platforms/android-35/android.jar}
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work"/{classes,dex}
compile() { java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 "$@"; }
./test.sh
compile -source 8 -target 8 -Xlint:-options -bootclasspath "$platform:$bt/core-lambda-stubs.jar" -d "$work/classes" src/*.java
"$bt/d8" --min-api 23 --lib "$platform" --output "$work/dex" "$work"/classes/app/asx/adaptercheck/*.class
"$bt/aapt2" compile --dir res -o "$work/res.zip"
"$bt/aapt2" link -I "$platform" --manifest AndroidManifest.xml -o "$work/base.apk" "$work/res.zip"
zip -qj "$work/base.apk" "$work/dex/classes.dex"
"$bt/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
key=${ASX_TEST_KEY:-$work/test.p12}
store_pass=${ASX_STORE_PASS:-android}
key_pass=${ASX_KEY_PASS:-$store_pass}
key_alias=${ASX_KEY_ALIAS:-test}
if [[ ! -e "$key" ]]; then
    keytool -genkeypair -keystore "$key" -storepass "$store_pass" -keypass "$key_pass" -alias "$key_alias" -keyalg RSA -keysize 2048 -validity 3650 -dname "CN=Diamond Controller Local Test"
fi
sign_args=(--ks "$key" --ks-pass "pass:$store_pass" --key-pass "pass:$key_pass")
if [[ -n "${ASX_KEY_ALIAS:-}" ]]; then
    sign_args+=(--ks-key-alias "$ASX_KEY_ALIAS")
fi
"$bt/apksigner" sign "${sign_args[@]}" --out Diamond-Controller.apk "$work/aligned.apk"
"$bt/apksigner" verify --verbose Diamond-Controller.apk
"$bt/aapt" dump badging Diamond-Controller.apk | sed -n '1,16p'
