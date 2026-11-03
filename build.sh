#!/usr/bin/env bash
set -euo pipefail

project_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
"$project_root/cpp/build.sh"
"$project_root/android/build.sh"
