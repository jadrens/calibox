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
# The emulator can be up before it can look up names.
for _ in {1..30}; do
  if adb shell ping -c 1 -W 1 cdn.jsdelivr.net 2>&1 | grep '^PING'; then break; fi
  sleep 2
done
work=/data/local/tmp/calibox
adb shell mkdir -p "$work"
adb push tools/rules.yaml "$work/config.yaml"
adb shell "NO_COLOR=1 $core --check -d $work -c $work/config.yaml" | tee check.log
# The app reads its progress bar from these lines.
grep -Eq 'downloading a missing database file="?geosite.dat"? received=0 total=0' check.log
adb shell ls "$work" | grep -i geosite.dat
# Importing a profile in the app compiles it in a step of its own, which also needs the databases.
adb shell mkdir -p "$work/import"
adb shell "CALIBOX_PREPARE_INPUT=$work/config.yaml CALIBOX_PREPARE_OUTPUT=$work/import/out.yaml CALIBOX_PREPARE_WORKDIR=$work/import CALIBOX_PREPARE_MODE=vpn CALIBOX_PREPARE_DEFAULTS=1 $core -V"
adb shell ls "$work/import" | grep -i geosite.dat
adb shell test -s "$work/import/out.yaml"
# Their dialogs would cover the window.
adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist "+$app"
adb logcat -c
adb shell am start -W -n "$app/dev.calibox.android.app.MainActivity"
sleep 15
adb exec-out screencap -p > shots/android.png
adb shell su 0 am broadcast -a dev.calibox.android.GEO_DOWNLOAD -p "$app" --es file geosite.dat --el received 5000000 --el total 12000000 || true
sleep 2
adb exec-out screencap -p > shots/android-download.png
adb logcat -d > shots/logcat.txt
if grep -A20 'FATAL EXCEPTION' shots/logcat.txt; then exit 1; fi
adb shell pidof "$app"
