#!/usr/bin/env bash
# Opens two offices side by side on a real Android and sends one a video.
set -eu
mkdir -p shots
shot() { adb exec-out screencap -p > "shots/$1.png"; }
adb shell pm disable-user --user 0 com.google.android.gms >/dev/null || true
for n in 1 2; do adb install -r apk/app-office$n-x86-debug.apk; done
for n in 1 2; do
  adb shell am start -W -n com.naimat.studio.office$n/com.naimat.studio.MainActivity
  sleep 35; shot office$n
done
ffmpeg -v error -f lavfi -i testsrc=s=360x640:d=1 v.mp4 2>/dev/null || head -c 9000 /dev/urandom > v.mp4
adb push v.mp4 /sdcard/Movies/v.mp4
adb shell am start -W -n com.naimat.studio.office1/com.naimat.studio.MainActivity -a android.intent.action.SEND -t video/mp4 --eu android.intent.extra.STREAM file:///sdcard/Movies/v.mp4
sleep 12; shot shared
for n in 1 2; do adb shell pidof com.naimat.studio.office$n && echo "ok   Studio $n is running"; done
adb logcat -d -s AndroidRuntime:E GeckoConsole:E | tail -40 | tee shots/log.txt
! grep -q FATAL shots/log.txt
