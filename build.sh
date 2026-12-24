#!/usr/bin/env bash
# Builds with the Android tools alone. ./build.sh debug|release, and the copy of
# Facebook's screens for the test with debug.
set -euo pipefail
cd "$(dirname "$0")"
KIND=${1:-debug}
T=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
L="$ANDROID_HOME/platforms/android-35/android.jar"
make() { # name, folder, resources
  local O=out/$1 S=$2; rm -rf "$O"; mkdir -p "$O"/{gen,classes,dex}
  local R=()
  if [ -n "$3" ]; then "$T/aapt2" compile --dir "$3" -o "$O/res.zip"; R=("$O/res.zip"); fi
  local X=(); [ "$KIND" = debug ] && X=(--debug-mode)
  "$T/aapt2" link -o "$O/base.apk" -I "$L" --manifest "$S/AndroidManifest.xml" --java "$O/gen" --min-sdk-version 30 --target-sdk-version 34 \
    --version-code "$(cat VERSION_CODE)" --version-name "$(cat VERSION)" "${X[@]}" "${R[@]}"
  javac -Xlint:all,-options,-serial,-classfile,-deprecation -source 17 -target 17 -encoding UTF-8 -classpath "$L" -d "$O/classes" $(find "$S/src" "$O/gen" -name '*.java')
  "$T/d8" --release --min-api 30 --lib "$L" --output "$O/dex" $(find "$O/classes" -name '*.class')
  (cd "$O/dex" && zip -q -X ../base.apk classes.dex)
  "$T/zipalign" -f -p 4 "$O/base.apk" "out/$1.apk"
}
mkdir -p out
make "auto-$KIND" . res
if [ "$KIND" = debug ]; then
  make mock mock ""
  rm -f out/k.p12; keytool -genkeypair -keystore out/k.p12 -storetype PKCS12 -storepass android -alias a -keyalg RSA -keysize 2048 -validity 999 -dname CN=debug
  for f in auto-debug mock; do "$T/apksigner" sign --ks out/k.p12 --ks-pass pass:android "out/$f.apk"; done
fi
ls -l out/*.apk
