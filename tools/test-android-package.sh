#!/usr/bin/env bash
# Installs an APK on a running emulator, runs its core and starts the app.
set -euxo pipefail
app=dev.calibox.tsu
mkdir -p shots
adb install "$1"
core=$(adb shell "ls /data/app/*/$app-*/lib/*/libcalibox.so 2>/dev/null || true" | tr -d '\r')
[ -n "$core" ] || core=$(adb shell pm path "$app" | sed 's/^package://; s#/base.apk.*#/lib/x86_64/libcalibox.so#' | tr -d '\r')
adb shell "$core" -V | grep calibox-core
# A new installation has no rule databases, so the check has to download the ones the rules need.
work=/data/local/tmp/calibox
adb shell mkdir -p "$work"
adb push tools/rules.yaml "$work/config.yaml"
adb shell "$core" --check -d "$work" -c "$work/config.yaml"
adb shell ls "$work" | grep -i geosite.dat
adb logcat -c
adb shell am start -W -n "$app/dev.calibox.android.app.MainActivity"
sleep 15
adb exec-out screencap -p > shots/android.png
adb logcat -d > shots/logcat.txt
if grep -A20 'FATAL EXCEPTION' shots/logcat.txt; then exit 1; fi
adb shell pidof "$app"
