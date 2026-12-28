#!/usr/bin/env bash
# Builds the app with the Android tools alone: no Gradle, no libraries.
set -euo pipefail
cd "$(dirname "$0")"
KIND=${1:-debug}
N=${2:-1}
T=$(ls -d "${ANDROID_HOME:?}"/build-tools/* | sort -V | tail -1)
P="$ANDROID_HOME/platforms/android-35/android.jar"
O=out/$KIND-$N
rm -rf "$O" && mkdir -p "$O/gen" "$O/classes" "$O/dex"
sed "s/officeN/office$N/g; s/Studio N/Studio $N/" AndroidManifest.xml > "$O/AndroidManifest.xml"
# Every office has its number and its color; they are the same as in YouTube Studio.
COLORS=(F7BD55 4FD0BD 7FB2FF FF9DBA C3E06A FFA36B C7A6FF E6E8F5 6FE07F FFE45C)
mkdir -p "$O/res" && cp -r res/* "$O/res/" && mkdir -p "$O/res/mipmap-xxxhdpi" && cp "icons/$N.png" "$O/res/mipmap-xxxhdpi/icon.png"
sed -i "s/#OFFICE/#${COLORS[$(((N - 1) % 10))]}/" "$O/res/values/styles.xml"
EXTRA=()
[ "$KIND" = debug ] && sed -i 's/usesCleartextTraffic="false"/usesCleartextTraffic="true"/' "$O/AndroidManifest.xml" && EXTRA=(--debug-mode)
"$T/aapt2" compile --dir "$O/res" -o "$O/res.zip"
"$T/aapt2" link -o "$O/base.apk" -I "$P" --manifest "$O/AndroidManifest.xml" --java "$O/gen" --custom-package com.naimat.tiktok -A assets \
  --min-sdk-version 30 --target-sdk-version 34 --version-code "$(cat VERSION_CODE)" --version-name "$(cat VERSION)" "${EXTRA[@]}" "$O/res.zip"
javac -Xlint:all,-options,-serial,-classfile,-deprecation -source 17 -target 17 -encoding UTF-8 -classpath "$P" -d "$O/classes" $(find src "$O/gen" -name '*.java')
"$T/d8" --release --min-api 30 --lib "$P" --output "$O/dex" $(find "$O/classes" -name '*.class')
(cd "$O/dex" && zip -q -X ../base.apk classes.dex)
"$T/zipalign" -f -p 4 "$O/base.apk" "$O/tiktok-$N-$KIND.apk"
if [ "$KIND" = debug ]; then
  [ -f out/debug.p12 ] || keytool -genkeypair -keystore out/debug.p12 -storetype PKCS12 -storepass android -alias a -keyalg RSA -keysize 2048 -validity 999 -dname CN=debug
  "$T/apksigner" sign --ks out/debug.p12 --ks-pass pass:android "$O/tiktok-$N-debug.apk"
fi
ls -l "$O"/*.apk
