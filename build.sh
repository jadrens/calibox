#!/usr/bin/env bash
set -euo pipefail

project_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
python3 "$project_root/tools/prepare_payload.py"
"$project_root/daemon/build.sh"
"$project_root/android/build.sh" "${1:-debug}"
