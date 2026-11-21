#!/system/bin/sh
DIR=/data/adb/mihomo
[ -x "$DIR/mihomod" ] || exit 1
touch "$DIR/.enabled" || exit 1
"$DIR/mihomod" </dev/null >/dev/null 2>&1 &
exit 0
