#!/bin/sh
# A picture of the home screen: taps Continue on the first-open Permissions page if it's there,
# then screenshots the app at a phone-sized resolution and prints it base64 in the log
# (between "===SHOT===" and "===END===").
adb shell wm size 1080x2340
adb shell wm density 440
adb shell am force-stop "$PKG"
sleep 2
adb shell am start -n "$PKG/$ACT"
sleep 12
for n in 1 2 3 4 5 6; do
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
  b=$(adb shell cat /sdcard/u.xml | tr '>' '\n' | grep 'text="Continue"' | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' | head -1)
  if [ -n "$b" ]; then
    set -- $b
    adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
    echo "SHOT: tapped Continue"
    sleep 8
    break
  fi
  adb shell cat /sdcard/u.xml | grep -q 'text="Permissions"' || break
  adb shell input swipe 540 1900 540 500 200
  sleep 2
done
adb exec-out screencap -p > shot-home.png
echo "===SHOT==="
base64 -w 100 shot-home.png | sed 's/^/B64 /'
echo "===END==="
