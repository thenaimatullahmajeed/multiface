#!/usr/bin/env bash
# Builds the app with the Android tools alone: no Gradle, no libraries.
set -euo pipefail
cd "$(dirname "$0")"
KIND=${1:-debug}
T=$(ls -d "${ANDROID_HOME:?}"/build-tools/* | sort -V | tail -1)
P="$ANDROID_HOME/platforms/android-35/android.jar"
O=out/$KIND
rm -rf "$O" && mkdir -p "$O/gen" "$O/classes" "$O/dex"
cp AndroidManifest.xml "$O/"
EXTRA=()
[ "$KIND" = debug ] && sed -i 's/usesCleartextTraffic="false"/usesCleartextTraffic="true"/' "$O/AndroidManifest.xml" && EXTRA=(--debug-mode)
"$T/aapt2" compile --dir res -o "$O/res.zip"
"$T/aapt2" link -o "$O/base.apk" -I "$P" --manifest "$O/AndroidManifest.xml" --java "$O/gen" --custom-package com.naimat.tiktok -A assets \
  --min-sdk-version 30 --target-sdk-version 34 --version-code "$(cat VERSION_CODE)" --version-name "$(cat VERSION)" "${EXTRA[@]}" "$O/res.zip"
javac -Xlint:all,-options,-serial,-classfile,-deprecation -source 17 -target 17 -encoding UTF-8 -classpath "$P" -d "$O/classes" $(find src "$O/gen" -name '*.java')
"$T/d8" --release --min-api 30 --lib "$P" --output "$O/dex" $(find "$O/classes" -name '*.class')
(cd "$O/dex" && zip -q -X ../base.apk classes.dex)
"$T/zipalign" -f -p 4 "$O/base.apk" "$O/tiktok-$KIND.apk"
if [ "$KIND" = debug ]; then
  keytool -genkeypair -keystore "$O/debug.p12" -storetype PKCS12 -storepass android -alias a -keyalg RSA -keysize 2048 -validity 999 -dname CN=debug
  "$T/apksigner" sign --ks "$O/debug.p12" --ks-pass pass:android "$O/tiktok-debug.apk"
fi
ls -l "$O"/*.apk
