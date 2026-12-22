#!/system/bin/sh
DIR=/data/adb/calibox
BRIDGE=dev.calibox.tsu:bridge
"$DIR/caliboxd" --stop >/dev/null 2>&1 || :
[ -x "$DIR/mihomod" ] && "$DIR/mihomod" --stop >/dev/null 2>&1 || :
rm -f "$DIR/.enabled" || exit 1

still_running() {
    for NAME in caliboxd mihomod calibox-core mihomo "$BRIDGE"; do
        PIDS=$(pidof "$NAME" 2>/dev/null)
        [ -n "$PIDS" ] && return 0
    done
    return 1
}

if sleep 0.2 >/dev/null 2>&1; then
    TRIES=50
    STEP=0.2
else
    TRIES=10
    STEP=1
fi

i=0
while [ "$i" -lt "$TRIES" ] && still_running; do
    sleep "$STEP"
    i=$((i + 1))
done

for NAME in caliboxd mihomod calibox-core mihomo "$BRIDGE"; do
    PIDS=$(pidof "$NAME" 2>/dev/null)
    [ -z "$PIDS" ] || kill -9 $PIDS 2>/dev/null
done
exit 0
