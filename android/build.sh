#!/usr/bin/env bash
# ./build.sh [debug|release] [arm64|x86_64]    CALIBOX_CORE=<file> uses a core that is already built.
set -euo pipefail

project_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
arch="${2:-arm64}"
dist="$project_root/dist"
if [[ "$arch" != arm64 ]]; then dist="$project_root/dist/$arch"; fi
python3 "$project_root/tools/prepare_payload.py" --arch "$arch" --output "$dist" ${CALIBOX_CORE:+--core "$CALIBOX_CORE"}
"$project_root/daemon/build.sh" "$arch" "$dist"
"$project_root/android/build.sh" "${1:-debug}" "$arch"
