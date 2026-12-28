#!/usr/bin/env bash
# A copy of Facebook's screens, for the test only.
set -euo pipefail
cd "$(dirname "$0")/.."
T=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1) P=$(ls -d "$ANDROID_HOME"/platforms/android-3[45] | tail -1)/android.jar M=out/mock
rm -rf "$M" && mkdir -p "$M/classes"
"$T/aapt2" link -o "$M/base.apk" -I "$P" --manifest mock/AndroidManifest.xml --min-sdk-version 30 --target-sdk-version 34 --debug-mode
javac -Xlint:none -source 17 -target 17 -classpath "$P" -d "$M/classes" $(find mock/src -name '*.java')
"$T/d8" --release --min-api 30 --lib "$P" --output "$M" $(find "$M/classes" -name '*.class')
(cd "$M" && zip -q -X base.apk classes.dex)
"$T/zipalign" -f -p 4 "$M/base.apk" out/face-copy.apk
keytool -genkeypair -keystore "$M/d.p12" -storetype PKCS12 -storepass android -alias a -keyalg RSA -keysize 2048 -validity 999 -dname CN=debug
"$T/apksigner" sign --ks "$M/d.p12" --ks-pass pass:android out/face-copy.apk
