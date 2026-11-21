#!/usr/bin/env bash
set -euo pipefail
project_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
test_build="$(mktemp -d)"
trap 'rm -rf -- "$test_build"' EXIT
javac -d "$test_build" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/AtomicFiles.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/CoreReadiness.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/app/PendingLogs.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/app/SelectionQueue.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/app/LatencyResults.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/app/RelayNames.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/app/ProfileDownload.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/app/Palette.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/app/Profiles.java" \
    "$project_root/android/app/src/main/java/dev/mihomod/bridge/app/PagerMotion.java" \
    "$project_root/tests/java/dev/mihomod/bridge/app/RegressionTests.java"
java -cp "$test_build" dev.mihomod.bridge.app.RegressionTests
python3 -m unittest discover -s "$project_root/tests" -p 'test_*.py'
