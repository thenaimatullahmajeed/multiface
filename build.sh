#!/usr/bin/env bash
# Builds the app with the Android tools alone: no Gradle, no libraries.
#   ./build.sh debug     signed with a throw-away key, may be pointed at test sites
#   ./build.sh release   unsigned; sign it with the app's own key
set -euo pipefail
cd "$(dirname "$0")"
KIND=${1:-debug}
SDK=${ANDROID_HOME:?}
T=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
P="$SDK/platforms/android-35/android.jar"
CODE=$(cat VERSION_CODE) NAME=$(cat VERSION)
O=out/$KIND
rm -rf "$O" && mkdir -p "$O/gen" "$O/classes" "$O/dex"
cp AndroidManifest.xml "$O/AndroidManifest.xml"
EXTRA=()
if [ "$KIND" = debug ]; then
  sed -i 's/usesCleartextTraffic="false"/usesCleartextTraffic="true"/' "$O/AndroidManifest.xml"
  EXTRA=(--debug-mode)
fi
"$T/aapt2" compile --dir res -o "$O/res.zip"
"$T/aapt2" link -o "$O/base.apk" -I "$P" --manifest "$O/AndroidManifest.xml" --java "$O/gen" -A assets \
  --min-sdk-version 30 --target-sdk-version 34 --version-code "$CODE" --version-name "$NAME" "${EXTRA[@]}" "$O/res.zip"
javac -Xlint:all,-options,-serial,-classfile -source 17 -target 17 -encoding UTF-8 -classpath "$P" -d "$O/classes" \
  $(find src "$O/gen" -name '*.java')
D8=(--release)
[ "$KIND" = debug ] && D8=(--debug)
"$T/d8" "${D8[@]}" --min-api 30 --lib "$P" --output "$O/dex" $(find "$O/classes" -name '*.class')
(cd "$O/dex" && zip -q -X ../base.apk classes.dex)
"$T/zipalign" -f -p 4 "$O/base.apk" "$O/MultiFace-$NAME-$KIND.apk"
if [ "$KIND" = debug ]; then
  keytool -genkeypair -keystore "$O/debug.p12" -storetype PKCS12 -storepass android -alias a -keyalg RSA -keysize 2048 -validity 999 -dname CN=debug
  "$T/apksigner" sign --ks "$O/debug.p12" --ks-pass pass:android "$O/MultiFace-$NAME-debug.apk"
  # A copy of Facebook's screens, for the test only.
  M=out/mock && rm -rf "$M" && mkdir -p "$M/classes"
  "$T/aapt2" link -o "$M/base.apk" -I "$P" --manifest mock/AndroidManifest.xml --min-sdk-version 30 --target-sdk-version 34 --debug-mode
  javac -Xlint:none -source 17 -target 17 -classpath "$P" -d "$M/classes" $(find mock/src -name '*.java')
  "$T/d8" --release --min-api 30 --lib "$P" --output "$M" $(find "$M/classes" -name '*.class')
  (cd "$M" && zip -q -X base.apk classes.dex)
  "$T/zipalign" -f -p 4 "$M/base.apk" out/face-copy.apk
  "$T/apksigner" sign --ks "$O/debug.p12" --ks-pass pass:android out/face-copy.apk
fi
ls -l "$O"/*.apk
