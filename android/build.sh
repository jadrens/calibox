#!/usr/bin/env bash
set -euo pipefail

android_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
project_root="$(cd -- "$android_root/.." && pwd)"
# Incremental APK packaging can preserve large gaps from an older, larger DEX.
# Build the distributable from a clean layout to keep this Java-only APK small.
"$android_root/gradlew" -p "$android_root" :app:clean :app:assembleDebug --no-daemon

apk="$android_root/app/build/outputs/apk/debug/app-debug.apk"
if [[ ! -f "$apk" ]]; then
    printf 'Gradle 构建完成，但找不到 APK：%s\n' "$apk" >&2
    exit 1
fi

install -m 644 "$apk" "$project_root/dist/mihomod-bridge.apk"
printf '已生成 %s\n' "$project_root/dist/mihomod-bridge.apk"
