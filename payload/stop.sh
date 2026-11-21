#!/system/bin/sh
DIR=/data/adb/mihomo
BRIDGE=com.calimoe.calibox:bridge
"$DIR/mihomod" --stop >/dev/null 2>&1 || :
rm -f "$DIR/.enabled" || exit 1
sleep 5
for NAME in mihomod mihomo "$BRIDGE"; do
    PIDS=$(pidof "$NAME" 2>/dev/null)
    [ -z "$PIDS" ] || kill -9 $PIDS 2>/dev/null
done
exit 0
