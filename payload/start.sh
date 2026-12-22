#!/system/bin/sh
DIR=/data/adb/calibox
[ -x "$DIR/caliboxd" ] || exit 1
touch "$DIR/.enabled" || exit 1
"$DIR/caliboxd" </dev/null >>"$DIR/calibox.log" 2>&1 &
exit 0
