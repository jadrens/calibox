#!/usr/bin/env bash
set -euo pipefail

android_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
project_root="$(cd -- "$android_root/.." && pwd)"
variant="${1:-debug}"
if [[ "$variant" != debug && "$variant" != release ]]; then
    printf 'Usage: %s [debug|release]\n' "$0" >&2
    exit 1
fi
# Incremental APK packaging can preserve large gaps from an older, larger DEX.
# Build the distributable from a clean layout to keep this Java-only APK small.
"$android_root/gradlew" -p "$android_root" :app:clean ":app:assemble${variant^}" --no-daemon

apk="$android_root/app/build/outputs/apk/$variant/app-$variant.apk"
if [[ ! -f "$apk" ]]; then
    printf 'Gradle 构建完成，但找不到 APK：%s\n' "$apk" >&2
    exit 1
fi

destination="$project_root/dist/mihomod-bridge.apk"
if [[ "$variant" == release ]]; then destination="$project_root/dist/mihomod-bridge-release.apk"; fi
install -m 644 "$apk" "$destination"
python3 "$project_root/tools/verify_apk.py" "$destination"
printf '已生成 %s\n' "$destination"
